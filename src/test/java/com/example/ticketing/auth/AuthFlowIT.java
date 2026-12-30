package com.example.ticketing.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.domain.AuditLog;
import com.example.ticketing.domain.RefreshToken;
import com.example.ticketing.domain.User;
import com.example.ticketing.repository.AuditLogRepository;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.IdempotencyKeyRepository;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.repository.UserRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthFlowIT {

	@Autowired
	private MockMvc mockMvc;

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

	@BeforeEach
	void resetDatabase() {
		// Deletion order follows the foreign keys: reservations point at events and
		// users,
		// and the other ITs (which share this in-memory database) may have left rows
		// behind.
		idempotencyKeyRepository.deleteAll();
		reservationRepository.deleteAll();
		eventDraftRepository.deleteAll();
		eventRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		auditLogRepository.deleteAll();
		userRepository.deleteAll();
	}

	@Test
	void registerCreatesTheUserAndNeverLeaksThePassword() throws Exception {
		MvcResult result = postJson("/api/auth/register",
				Map.of("email", "New@Example.com", "password", "Password123!"));

		assertThat(result.getResponse().getStatus()).isEqualTo(201);
		JsonNode body = body(result);
		assertThat(body.get("email").asString()).isEqualTo("new@example.com");
		assertThat(body.get("roles")).hasSize(1);
		assertThat(body.get("roles").get(0).asString()).isEqualTo("CUSTOMER");
		assertThat(body.has("password")).isFalse();
		assertThat(body.has("passwordHash")).isFalse();
		assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
				.isEqualTo("/api/users/" + body.get("id").asString());

		User stored = userRepository.findByEmail("new@example.com").orElseThrow();
		assertThat(stored.getPasswordHash()).startsWith("$2a$12$").doesNotContain("Password123!");
	}

	@Test
	void duplicateRegistrationReturns409ProblemDetail() throws Exception {
		register("dup@example.com", "Password123!");

		MvcResult duplicate = postJson("/api/auth/register",
				Map.of("email", "dup@example.com", "password", "Password123!"));

		assertThat(duplicate.getResponse().getStatus()).isEqualTo(409);
		assertThat(duplicate.getResponse().getContentType()).isEqualTo("application/problem+json");
		JsonNode body = body(duplicate);
		assertThat(body.get("status").asInt()).isEqualTo(409);
		assertThat(body.get("code").asString()).isEqualTo("EMAIL_ALREADY_REGISTERED");
		assertThat(body.get("type").asString()).endsWith("/email-already-registered");
		assertThat(body.get("instance").asString()).isEqualTo("/api/auth/register");
	}

	@Test
	void selfAssigningAdminIsRejected() throws Exception {
		MvcResult result = postJson("/api/auth/register",
				Map.of("email", "root@example.com", "password", "Password123!", "role", "ADMIN"));

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		assertThat(body(result).get("code").asString()).isEqualTo("INVALID_REQUEST");
	}

	@Test
	void invalidPayloadReturns400WithFieldErrors() throws Exception {
		MvcResult result = postJson("/api/auth/register",
				Map.of("email", "not-an-email", "password", "short"));

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		assertThat(result.getResponse().getContentType()).isEqualTo("application/problem+json");
		JsonNode body = body(result);
		assertThat(body.get("code").asString()).isEqualTo("VALIDATION_FAILED");
		List<String> fields = new ArrayList<>();
		body.get("errors").forEach(error -> fields.add(error.get("field").asString()));
		assertThat(fields).contains("email", "password");
	}

	@Test
	void wrongPasswordAndUnknownEmailProduceTheSameResponse() throws Exception {
		register("known@example.com", "Password123!");

		MvcResult wrongPassword = postJson("/api/auth/login",
				Map.of("email", "known@example.com", "password", "WrongPassword1!"));
		MvcResult unknownEmail = postJson("/api/auth/login",
				Map.of("email", "nobody@example.com", "password", "WrongPassword1!"));

		assertThat(wrongPassword.getResponse().getStatus()).isEqualTo(401);
		assertThat(unknownEmail.getResponse().getStatus()).isEqualTo(401);
		assertThat(body(wrongPassword).get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
		// Identical body, so the endpoint cannot be used to enumerate accounts.
		assertThat(wrongPassword.getResponse().getContentAsString())
				.isEqualTo(unknownEmail.getResponse().getContentAsString());
	}

	@Test
	void loginIssuesATokenPairAndRefreshRotatesIt() throws Exception {
		register("rot@example.com", "Password123!");

		MvcResult login = postJson("/api/auth/login", Map.of("email", "rot@example.com", "password", "Password123!"));

		assertThat(login.getResponse().getStatus()).isEqualTo(200);
		JsonNode tokens = body(login);
		assertThat(tokens.get("tokenType").asString()).isEqualTo("Bearer");
		assertThat(tokens.get("expiresInSeconds").asLong()).isEqualTo(900);
		assertThat(tokens.get("refreshExpiresInSeconds").asLong()).isEqualTo(604800);
		String firstRefreshToken = tokens.get("refreshToken").asString();
		assertThat(tokens.get("accessToken").asString()).isNotBlank();

		List<RefreshToken> stored = refreshTokenRepository.findAll();
		assertThat(stored).hasSize(1);
		assertThat(stored.get(0).getTokenHash()).hasSize(64).isNotEqualTo(firstRefreshToken);

		MvcResult refreshed = postJson("/api/auth/refresh", Map.of("refreshToken", firstRefreshToken));

		assertThat(refreshed.getResponse().getStatus()).isEqualTo(200);
		JsonNode rotated = body(refreshed);
		assertThat(rotated.get("refreshToken").asString()).isNotEqualTo(firstRefreshToken);
		assertThat(rotated.get("accessToken").asString()).isNotBlank();
	}

	@Test
	void replayingARotatedRefreshTokenRevokesTheWholeFamily() throws Exception {
		register("reuse@example.com", "Password123!");
		String firstRefreshToken = body(
				postJson("/api/auth/login", Map.of("email", "reuse@example.com", "password", "Password123!")))
				.get("refreshToken")
				.asString();
		String secondRefreshToken = body(
				postJson("/api/auth/refresh", Map.of("refreshToken", firstRefreshToken)))
				.get("refreshToken")
				.asString();

		MvcResult replay = postJson("/api/auth/refresh", Map.of("refreshToken", firstRefreshToken));
		assertThat(replay.getResponse().getStatus()).isEqualTo(401);
		assertThat(body(replay).get("code").asString()).isEqualTo("INVALID_REFRESH_TOKEN");

		// The legitimate successor token died with the family.
		MvcResult successor = postJson("/api/auth/refresh", Map.of("refreshToken", secondRefreshToken));
		assertThat(successor.getResponse().getStatus()).isEqualTo(401);
	}

	@Test
	void unknownRefreshTokenIsRejected() throws Exception {
		MvcResult result = postJson("/api/auth/refresh", Map.of("refreshToken", "not-a-real-token"));

		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		assertThat(body(result).get("code").asString()).isEqualTo("INVALID_REFRESH_TOKEN");
	}

	@Test
	void protectedEndpointRequiresABearerToken() throws Exception {
		MvcResult result = mockMvc.perform(get("/api/users/me")).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
		assertThat(result.getResponse().getContentType()).isEqualTo("application/problem+json");
		assertThat(body(result).get("code").asString()).isEqualTo("UNAUTHORIZED");
	}

	@Test
	void validTokenIdentifiesTheCurrentUserAndTamperedTokensAreRejected() throws Exception {
		String userId = register("me@example.com", "Password123!").get("id").asString();
		String accessToken = accessToken("me@example.com", "Password123!");

		MvcResult ok = mockMvc
				.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
				.andReturn();

		assertThat(ok.getResponse().getStatus()).isEqualTo(200);
		assertThat(body(ok).get("id").asString()).isEqualTo(userId);
		assertThat(body(ok).get("email").asString()).isEqualTo("me@example.com");

		// Tamper in the middle of the signature segment; its final character holds
		// padding
		// bits only, so flipping it would not necessarily invalidate the signature.
		String[] parts = accessToken.split("\\.");
		char[] signature = parts[2].toCharArray();
		int middle = signature.length / 2;
		signature[middle] = (signature[middle] == 'A') ? 'B' : 'A';
		String tampered = parts[0] + "." + parts[1] + "." + new String(signature);
		MvcResult rejected = mockMvc
				.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tampered))
				.andReturn();

		assertThat(rejected.getResponse().getStatus()).isEqualTo(401);
		assertThat(rejected.getResponse().getContentType()).isEqualTo("application/problem+json");
	}

	@Test
	void auditTrailRecordsEveryAuthEventWithoutStoringSecrets() throws Exception {
		String email = "audit@example.com";
		String password = "Password123!";
		JsonNode registered = register(email, password);
		String userId = registered.get("id").asString();

		postJson("/api/auth/login", Map.of("email", email, "password", "WrongPassword1!"));
		JsonNode tokens = body(postJson("/api/auth/login", Map.of("email", email, "password", password)));
		String refreshToken = tokens.get("refreshToken").asString();
		postJson("/api/auth/refresh", Map.of("refreshToken", refreshToken));
		postJson("/api/auth/refresh", Map.of("refreshToken", refreshToken));

		Set<AuditAction> actions = auditLogRepository.findAll()
				.stream()
				.map(AuditLog::getAction)
				.collect(java.util.stream.Collectors.toSet());
		assertThat(actions).containsExactlyInAnyOrder(AuditAction.USER_REGISTERED, AuditAction.LOGIN_FAILED,
				AuditAction.LOGIN_SUCCEEDED, AuditAction.TOKEN_REFRESHED,
				AuditAction.REFRESH_TOKEN_REUSE_DETECTED);

		AuditLog failedLogin = auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.LOGIN_FAILED)
				.get(0);
		assertThat(failedLogin.getActorId()).isNull();
		assertThat(failedLogin.getResourceId()).isEqualTo(email);

		AuditLog succeededLogin = auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.LOGIN_SUCCEEDED)
				.get(0);
		assertThat(succeededLogin.getActorId().toString()).isEqualTo(userId);

		List<String> auditedValues = auditLogRepository.findAll()
				.stream()
				.flatMap(log -> Stream.of(log.getResourceId(), log.getIp(), log.getUserAgent(),
						log.getAction().name()))
				.filter(Objects::nonNull)
				.toList();
		assertThat(auditedValues).noneMatch(value -> value.contains(password))
				.noneMatch(value -> value.contains(refreshToken))
				.noneMatch(value -> value.contains(tokens.get("accessToken").asString()));
	}

	private JsonNode register(String email, String password) throws Exception {
		MvcResult result = postJson("/api/auth/register", Map.of("email", email, "password", password));
		assertThat(result.getResponse().getStatus()).isEqualTo(201);
		return body(result);
	}

	private String accessToken(String email, String password) throws Exception {
		MvcResult result = postJson("/api/auth/login", Map.of("email", email, "password", password));
		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		return body(result).get("accessToken").asString();
	}

	private MvcResult postJson(String path, Object payload) throws Exception {
		return mockMvc
				.perform(post(path).contentType(MediaType.APPLICATION_JSON)
						.content(jsonMapper.writeValueAsString(payload)))
				.andReturn();
	}

	private JsonNode body(MvcResult result) throws Exception {
		return jsonMapper.readTree(result.getResponse().getContentAsString());
	}

}
