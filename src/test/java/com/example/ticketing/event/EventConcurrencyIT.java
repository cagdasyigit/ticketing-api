package com.example.ticketing.event;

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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

import com.example.ticketing.domain.Event;
import com.example.ticketing.enums.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.repository.AuditLogRepository;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.UserRepository;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-HTTP concurrency tests (random port, blocking {@link RestClient},
 * threads released by a
 * common gate). MockMvc would serialise through a single dispatcher, so it
 * cannot exercise
 * the optimistic-lock and unique-constraint paths these scenarios rely on.
 *
 * Assertions are written around what is guaranteed under any interleaving: a
 * publish race has
 * exactly one winner; edit races never produce a 5xx and never leave more than
 * one draft.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class EventConcurrencyIT {

	private static final String PASSWORD = "Password123!";

	private static final String STARTS_AT = Instant.now()
			.plus(Duration.ofDays(10))
			.truncatedTo(ChronoUnit.SECONDS)
			.toString();

	private static final String ENDS_AT = Instant.parse(STARTS_AT).plus(Duration.ofHours(2)).toString();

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
	private PasswordEncoder passwordEncoder;

	@Autowired
	private Clock clock;

	private RestClient restClient;

	private String organizerToken;

	@BeforeEach
	void setUp() {
		eventDraftRepository.deleteAll();
		eventRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		auditLogRepository.deleteAll();
		userRepository.deleteAll();

		int port = Integer.parseInt(environment.getProperty("local.server.port"));
		restClient = RestClient.create("http://localhost:" + port);

		userRepository.save(User.register("org@example.com", passwordEncoder.encode(PASSWORD), Set.of(Role.ORGANIZER),
				clock.instant()));
		organizerToken = login("org@example.com");
	}

	@Test
	void concurrentPublishOfOneDraftHasExactlyOneWinner() throws Exception {
		String eventId = createEvent("Race to publish");

		List<Integer> statuses = concurrently(4, ignored -> publish(eventId));

		assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
		assertThat(statuses).filteredOn(status -> status != 200).allMatch(status -> status == 409);
		assertThat(event(eventId).isPublished()).isTrue();
	}

	@Test
	void concurrentPublishesWithAPendingDraftLeaveOneConsistentState() throws Exception {
		String eventId = createEvent("Race to apply");
		assertThat(publish(eventId)).isEqualTo(200);
		assertThat(revise(eventId, "Applied revision")).isEqualTo(200);

		List<Integer> statuses = concurrently(4, ignored -> publish(eventId));

		assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
		assertThat(statuses).filteredOn(status -> status != 200).allMatch(status -> status == 409);
		assertThat(eventDraftRepository.count()).isZero();
		assertThat(event(eventId).getTitle()).isEqualTo("Applied revision");
	}

	@Test
	void concurrentFirstRevisionsNeverFailWithServerErrorAndCreateOneDraft() throws Exception {
		String eventId = createEvent("Published then edited");
		assertThat(publish(eventId)).isEqualTo(200);

		List<Integer> statuses = concurrently(4, index -> revise(eventId, "First revision " + index));

		assertThat(statuses).allMatch(status -> status == 200 || status == 409);
		assertThat(statuses).anyMatch(status -> status == 200);
		assertThat(eventDraftRepository.count()).isEqualTo(1);
		// The live row is untouched by draft edits.
		assertThat(event(eventId).getTitle()).isEqualTo("Published then edited");
	}

	@Test
	void concurrentEditsOfAnExistingDraftAreConflictSafe() throws Exception {
		String eventId = createEvent("Draft contention");
		assertThat(publish(eventId)).isEqualTo(200);
		assertThat(revise(eventId, "Initial revision")).isEqualTo(200);

		List<Integer> statuses = concurrently(4, index -> revise(eventId, "Concurrent revision " + index));

		assertThat(statuses).allMatch(status -> status == 200 || status == 409);
		assertThat(statuses).anyMatch(status -> status == 200);
		assertThat(eventDraftRepository.count()).isEqualTo(1);
		assertThat(event(eventId).getTitle()).isEqualTo("Draft contention");
	}

	private List<Integer> concurrently(int threads, IntFunction<Integer> task) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch startGate = new CountDownLatch(1);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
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

			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> future : futures) {
				statuses.add(future.get(20, TimeUnit.SECONDS));
			}
			return statuses;
		} finally {
			executor.shutdownNow();
		}
	}

	private String createEvent(String title) {
		String response = restClient.post()
				.uri("/api/events")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + organizerToken)
				.contentType(MediaType.APPLICATION_JSON)
				.body(jsonMapper.writeValueAsString(payload(title)))
				.retrieve()
				.body(String.class);
		return jsonMapper.readTree(response).get("id").asString();
	}

	private int publish(String eventId) {
		return restClient.post()
				.uri("/api/events/" + eventId + "/publish")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + organizerToken)
				.exchange((request, response) -> response.getStatusCode().value());
	}

	private int revise(String eventId, String title) {
		return restClient.put()
				.uri("/api/events/" + eventId)
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + organizerToken)
				.contentType(MediaType.APPLICATION_JSON)
				.body(jsonMapper.writeValueAsString(payload(title)))
				.exchange((request, response) -> response.getStatusCode().value());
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

	private static Map<String, Object> payload(String title) {
		return Map.of("title", title, "venue", "Hall", "startsAt", STARTS_AT, "endsAt", ENDS_AT, "capacity", 100);
	}

}
