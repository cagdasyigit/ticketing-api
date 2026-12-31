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

import com.example.ticketing.domain.User;
import com.example.ticketing.enums.Role;
import com.example.ticketing.repository.AuditLogRepository;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.IdempotencyKeyRepository;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.repository.ReservationSeatRepository;
import com.example.ticketing.repository.UserRepository;
import com.example.ticketing.service.ReservationService;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-HTTP concurrency tests for the no-oversell guarantee of seat-number
 * bookings. Threads are released by a common gate against a running server so
 * requests genuinely overlap.
 *
 * The assertions describe what is guaranteed under any interleaving: a seat can
 * be booked exactly once (the unique constraint on event_id + seat_no decides),
 * duplicate Idempotency-Keys produce one reservation, and every state
 * transition
 * is won by exactly one caller, so seats are released exactly once.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ReservationConcurrencyIT {

    private static final String PASSWORD = "Password123!";

    private static final Instant STARTS_AT_INSTANT = Instant.now().plus(Duration.ofDays(10))
            .truncatedTo(ChronoUnit.SECONDS);

    private static final String STARTS_AT = STARTS_AT_INSTANT.toString();

    private static final String ENDS_AT = STARTS_AT_INSTANT.plus(Duration.ofHours(2)).toString();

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
    private ReservationSeatRepository reservationSeatRepository;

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
        reservationSeatRepository.deleteAll();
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
    void concurrentBookingsOfTheSameSeatHaveExactlyOneWinner() throws Exception {
        String eventId = createPublishedEvent(List.of("A"), 10);

        List<Result> results = runConcurrently(24, index -> book(eventId, List.of("A1"), "same-seat-" + index));

        assertThat(results).filteredOn(result -> result.status() == 201).hasSize(1);
        assertThat(results).filteredOn(result -> result.status() != 201)
                .allMatch(result -> result.status() == 409 && result.code().equals("SEAT_UNAVAILABLE"));
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsHeld(eventId)).containsExactly("A1");
    }

    @Test
    void concurrentBookingsOfDistinctSeatsAllSucceed() throws Exception {
        String eventId = createPublishedEvent(List.of("A", "B", "C"), 10);
        List<String> seatNumbers = List.of("A1", "A2", "A3", "A4", "A5", "A6", "A7", "A8", "A9", "A10", "B1", "B2",
                "B3", "B4", "B5", "B6", "B7", "B8", "B9", "B10", "C1", "C2", "C3", "C4");

        List<Integer> statuses = runConcurrently(24, index -> book(eventId, List.of(seatNumbers.get(index)),
                "distinct-" + index).status());

        assertThat(statuses).allMatch(status -> status == 201);
        assertThat(reservationRepository.count()).isEqualTo(24);
        assertThat(reservationSeatRepository.count()).isEqualTo(24);
    }

    @Test
    void overlappingSeatRequestsNeverDoubleBookASeat() throws Exception {
        String eventId = createPublishedEvent(List.of("A"), 10);
        List<List<String>> requests = List.of(List.of("A1", "A2"), List.of("A2", "A3"));

        List<Result> results = runConcurrently(2, index -> book(eventId, requests.get(index), "overlap-" + index));

        assertThat(results).filteredOn(result -> result.status() == 201).hasSize(1);
        assertThat(results).filteredOn(result -> result.status() != 201)
                .allMatch(result -> result.status() == 409 && result.code().equals("SEAT_UNAVAILABLE"));
        assertThat(reservationRepository.count()).isEqualTo(1);
        // All or nothing: the winner holds both of its seats and the loser none.
        assertThat(seatsHeld(eventId)).isIn(List.of("A1", "A2"), List.of("A2", "A3"));
        assertThat(reservationSeatRepository.count()).isEqualTo(2);
    }

    @Test
    void concurrentDuplicatesOfOneIdempotencyKeyCreateASingleReservation() throws Exception {
        String eventId = createPublishedEvent(List.of("A"), 10);

        List<Result> results = runConcurrently(8, index -> book(eventId, List.of("A1", "A2"), "same-key"));

        assertThat(results).allMatch(result -> result.status() == 201);
        List<String> ids = results.stream().map(Result::reservationId).distinct().toList();
        assertThat(ids).hasSize(1);
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsHeld(eventId)).containsExactly("A1", "A2");
    }

    @Test
    void concurrentConfirmsHaveExactlyOneWinner() throws Exception {
        String eventId = createPublishedEvent(List.of("A"), 10);
        String reservationId = book(eventId, List.of("A1", "A2"), "confirm-race-key").reservationId();

        List<Integer> statuses = runConcurrently(4, index -> confirm(reservationId));

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(statuses).filteredOn(status -> status != 200).allMatch(status -> status == 409);
        assertThat(seatsHeld(eventId)).containsExactly("A1", "A2");
        assertThat(auditLogRepository.findAll()).extracting(entry -> entry.getAction())
                .filteredOn(action -> action.name().equals("RESERVATION_CONFIRMED"))
                .hasSize(1);
    }

    @Test
    void concurrentCancelsReleaseTheSeatsExactlyOnce() throws Exception {
        String eventId = createPublishedEvent(List.of("A"), 10);
        String reservationId = book(eventId, List.of("A1", "A2", "A3"), "cancel-race-key").reservationId();

        List<Integer> statuses = runConcurrently(4, index -> cancel(reservationId));

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(statuses).filteredOn(status -> status != 200).allMatch(status -> status == 409);
        assertThat(seatsHeld(eventId)).isEmpty();
        // Once released, the seats can be booked again immediately.
        assertThat(book(eventId, List.of("A1", "A2", "A3"), "rebook-after-cancel").status()).isEqualTo(201);
        assertThat(seatsHeld(eventId)).containsExactly("A1", "A2", "A3");
    }

    @Test
    void aCancelRacingTheExpirySweepReleasesTheSeatsExactlyOnce() throws Exception {
        String eventId = createPublishedEvent(List.of("A"), 10);
        String reservationId = book(eventId, List.of("A1", "A2", "A3"), "expiry-race-key").reservationId();
        backdateHold(reservationId);

        List<Integer> statuses = runConcurrently(4, index -> index % 2 == 0 ? cancel(reservationId) : sweep());

        // Each side may lose to the other, but the seats go back exactly once.
        assertThat(statuses).allMatch(status -> status == 200 || status == 409);
        assertThat(seatsHeld(eventId)).isEmpty();
        assertThat(reservationRepository.findById(UUID.fromString(reservationId)).orElseThrow().getStatus()
                .name()).isEqualTo("CANCELLED");
        assertThat(book(eventId, List.of("A1"), "rebook-after-sweep").status()).isEqualTo(201);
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

    private Result book(String eventId, List<String> seatNumbers, String idempotencyKey) {
        return restClient.post()
                .uri("/api/events/" + eventId + "/reservations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(Map.of("seatNumbers", seatNumbers)))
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

    private String createPublishedEvent(List<String> rows, int seatsPerRow) {
        String response = restClient.post()
                .uri("/api/events")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + organizerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(Map.of("title", "Seat race", "venue", "Hall", "startsAt",
                        STARTS_AT, "endsAt", ENDS_AT, "seatMap",
                        Map.of("rows", rows, "seatsPerRow", seatsPerRow))))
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

    /** The seats currently held for an event, ordered by row and number. */
    private List<String> seatsHeld(String eventId) {
        return reservationSeatRepository.findSeatNosByEventId(UUID.fromString(eventId));
    }

    private void backdateHold(String reservationId) {
        jdbcTemplate.update("update reservations set expires_at = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(3600)), UUID.fromString(reservationId));
    }

    private record Result(int status, String body) {

        String reservationId() {
            return MAPPER.readTree(body).get("id").asString();
        }

        String code() {
            return MAPPER.readTree(body).path("code").asString("");
        }

    }

}
