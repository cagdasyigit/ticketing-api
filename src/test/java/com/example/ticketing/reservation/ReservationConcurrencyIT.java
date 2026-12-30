package com.example.ticketing.reservation;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.User;
import com.example.ticketing.enums.Role;
import com.example.ticketing.repository.AuditLogRepository;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.IdempotencyKeyRepository;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.repository.UserRepository;
import com.example.ticketing.service.ReservationService;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-HTTP concurrency tests for the no-oversell guarantees. Threads are
 * released by a
 * common gate against a running server so requests genuinely overlap.
 *
 * The assertions describe what is guaranteed under any interleaving: a seat
 * claim race has
 * exactly one winner per free seat, duplicate Idempotency-Keys produce one
 * reservation, and
 * every state transition (confirm, cancel, expiry) is won by exactly one
 * caller, so seats
 * are released exactly once.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ReservationConcurrencyIT {

    private static final String PASSWORD = "Password123!";

    private static final String STARTS_AT = Instant.now().plus(Duration.ofDays(10))
            .truncatedTo(ChronoUnit.SECONDS)
            .toString();

    private static final String ENDS_AT = Instant.parse(STARTS_AT).plus(Duration.ofHours(2)).toString();

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Autowired
    private Environment environment;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private EventDraftRepository eventDraftRepository;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private Clock clock;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private RestClient restClient;

    private String organizerToken;

    private String customerToken;

    @BeforeEach
    void setUp() {
        idempotencyKeyRepository.deleteAll();
        reservationRepository.deleteAll();
        eventDraftRepository.deleteAll();
        eventRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        auditLogRepository.deleteAll();
        userRepository.deleteAll();

        int port = Integer.parseInt(environment.getProperty("local.server.port"));
        restClient = RestClient.create("http://localhost:" + port);

        userRepository.save(User.register("org@example.com", passwordEncoder.encode(PASSWORD), Set.of(Role.ORGANIZER),
                clock.instant()));
        userRepository.save(User.register("buyer@example.com", passwordEncoder.encode(PASSWORD), Set.of(Role.CUSTOMER),
                clock.instant()));
        organizerToken = login("org@example.com");
        customerToken = login("buyer@example.com");
    }

    @Test
    void concurrentBookingsNeverOversellTheEvent() throws Exception {
        String eventId = createPublishedEvent(10);

        List<Integer> statuses = runConcurrently(24, index -> book(eventId, 1, "seat-" + index).status());

        assertThat(statuses).filteredOn(status -> status == 201).hasSize(10);
        assertThat(statuses).filteredOn(status -> status != 201).allMatch(status -> status == 409);
        assertThat(event(eventId).getReservedSeats()).isEqualTo(10);
        assertThat(event(eventId).seatsAvailable()).isZero();
        assertThat(reservationRepository.count()).isEqualTo(10);
    }

    @Test
    void concurrentDuplicatesOfOneIdempotencyKeyCreateASingleReservation() throws Exception {
        String eventId = createPublishedEvent(10);

        List<Result> results = runConcurrently(8, index -> book(eventId, 2, "same-key"));

        assertThat(results).allMatch(result -> result.status() == 201);
        List<String> ids = results.stream().map(Result::reservationId).distinct().toList();
        assertThat(ids).hasSize(1);
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(event(eventId).getReservedSeats()).isEqualTo(2);
    }

    @Test
    void concurrentConfirmsHaveExactlyOneWinner() throws Exception {
        String eventId = createPublishedEvent(10);
        String reservationId = book(eventId, 2, "confirm-race-key").reservationId();

        List<Integer> statuses = runConcurrently(4, index -> confirm(reservationId));

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(statuses).filteredOn(status -> status != 200).allMatch(status -> status == 409);
        assertThat(event(eventId).getReservedSeats()).isEqualTo(2);
        assertThat(auditLogRepository.findAll()).extracting(entry -> entry.getAction())
                .filteredOn(action -> action.name().equals("RESERVATION_CONFIRMED"))
                .hasSize(1);
    }

    @Test
    void concurrentCancelsReleaseTheSeatsExactlyOnce() throws Exception {
        String eventId = createPublishedEvent(10);
        String reservationId = book(eventId, 3, "cancel-race-key").reservationId();

        List<Integer> statuses = runConcurrently(4, index -> cancel(reservationId));

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(statuses).filteredOn(status -> status != 200).allMatch(status -> status == 409);
        assertThat(event(eventId).getReservedSeats()).isZero();
        assertThat(event(eventId).seatsAvailable()).isEqualTo(10);
    }

    @Test
    void aCancelRacingTheExpirySweepReleasesTheSeatsExactlyOnce() throws Exception {
        String eventId = createPublishedEvent(10);
        String reservationId = book(eventId, 3, "expiry-race-key").reservationId();
        backdateHold(reservationId);

        List<Integer> statuses = runConcurrently(4, index -> index % 2 == 0 ? cancel(reservationId) : sweep());

        // Each side may lose to the other, but the seats go back exactly once.
        assertThat(statuses).allMatch(status -> status == 200 || status == 409);
        assertThat(event(eventId).getReservedSeats()).isZero();
        assertThat(event(eventId).seatsAvailable()).isEqualTo(10);
        assertThat(reservationRepository.findById(UUID.fromString(reservationId)).orElseThrow().getStatus()
                .name()).isEqualTo("CANCELLED");
    }

    private <T> List<T> runConcurrently(int threads, IntFunction<T> task) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    startGate.await();
                    return task.apply(index);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private Result book(String eventId, int seats, String idempotencyKey) {
        return restClient.post()
                .uri("/api/events/" + eventId + "/reservations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(Map.of("seats", seats)))
                .exchange((request, response) -> new Result(response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
    }

    private int confirm(String reservationId) {
        return restClient.post()
                .uri("/api/reservations/" + reservationId + "/confirm")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                .exchange((request, response) -> response.getStatusCode().value());
    }

    private int cancel(String reservationId) {
        return restClient.post()
                .uri("/api/reservations/" + reservationId + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                .exchange((request, response) -> response.getStatusCode().value());
    }

    /**
     * Runs the expiry sweep in-process and reports 200 when it expired at least one
     * hold.
     */
    private int sweep() {
        return reservationService.expireOverdueReservations() > 0 ? 200 : 409;
    }

    private String createPublishedEvent(int capacity) {
        String response = restClient.post()
                .uri("/api/events")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + organizerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(Map.of("title", "Seat race", "venue", "Hall", "startsAt",
                        STARTS_AT, "endsAt", ENDS_AT, "capacity", capacity)))
                .retrieve()
                .body(String.class);
        String eventId = jsonMapper.readTree(response).get("id").asString();
        restClient.post()
                .uri("/api/events/" + eventId + "/publish")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + organizerToken)
                .retrieve()
                .toBodilessEntity();
        return eventId;
    }

    private String login(String email) {
        String response = restClient.post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD)))
                .retrieve()
                .body(String.class);
        return jsonMapper.readTree(response).get("accessToken").asString();
    }

    private Event event(String eventId) {
        return eventRepository.findById(UUID.fromString(eventId)).orElseThrow();
    }

    private void backdateHold(String reservationId) {
        jdbcTemplate.update("update reservations set expires_at = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(3600)), UUID.fromString(reservationId));
    }

    private record Result(int status, String body) {

        String reservationId() {
            return MAPPER.readTree(body).get("id").asString();
        }

    }

}
