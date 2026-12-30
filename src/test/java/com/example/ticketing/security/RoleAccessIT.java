package com.example.ticketing.security;

import java.time.Clock;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.enums.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.repository.AuditLogRepository;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.IdempotencyKeyRepository;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.repository.UserRepository;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Role-based access rules on a real endpoint guarded by {@code @PreAuthorize}:
 * a user may read
 * their own profile, an admin may read anyone's, nobody else may read another
 * user.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoleAccessIT {

	private static final String PASSWORD = "Password123!";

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

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private Clock clock;

	private User customerA;

	private User customerB;

	@BeforeEach
	void setUp() {
		// Child rows first: other test classes leave reservations and idempotency keys
		// behind in the shared in-memory database.
		idempotencyKeyRepository.deleteAll();
		reservationRepository.deleteAll();
		eventDraftRepository.deleteAll();
		eventRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		auditLogRepository.deleteAll();
		userRepository.deleteAll();
		customerA = saveUser("customer-a@example.com", Role.CUSTOMER);
		customerB = saveUser("customer-b@example.com", Role.CUSTOMER);
		// adminCanReadAnyProfile and organizerGetsNoPrivilegeOverOtherUsers log in as
		// these.
		saveUser("admin@example.com", Role.ADMIN);
		saveUser("organizer@example.com", Role.ORGANIZER);
	}

	@Test
	void customerCanReadOwnProfile() throws Exception {
		MvcResult result = getProfile(customerA.getId().toString(), "customer-a@example.com");

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
	}

	@Test
	void customerCannotReadAnotherCustomersProfile() throws Exception {
		MvcResult result = getProfile(customerB.getId().toString(), "customer-a@example.com");

		assertThat(result.getResponse().getStatus()).isEqualTo(403);
		assertThat(result.getResponse().getContentType()).isEqualTo("application/problem+json");
		assertThat(jsonMapper.readTree(result.getResponse().getContentAsString()).get("code").asString())
				.isEqualTo("ACCESS_DENIED");
	}

	@Test
	void adminCanReadAnyProfile() throws Exception {
		MvcResult result = getProfile(customerA.getId().toString(), "admin@example.com");

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
	}

	@Test
	void organizerGetsNoPrivilegeOverOtherUsers() throws Exception {
		MvcResult result = getProfile(customerA.getId().toString(), "organizer@example.com");

		assertThat(result.getResponse().getStatus()).isEqualTo(403);
	}

	@Test
	void readingAProfileWithoutATokenIs401() throws Exception {
		MvcResult result = mockMvc.perform(get("/api/users/" + customerA.getId())).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(401);
	}

	private MvcResult getProfile(String targetUserId, String callerEmail) throws Exception {
		return mockMvc
				.perform(get("/api/users/" + targetUserId).header(HttpHeaders.AUTHORIZATION,
						"Bearer " + accessToken(callerEmail)))
				.andReturn();
	}

	private String accessToken(String email) throws Exception {
		MvcResult result = mockMvc
				.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content(jsonMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
				.andReturn();
		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		return jsonMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asString();
	}

	private User saveUser(String email, Role role) {
		return userRepository
				.save(User.register(email, passwordEncoder.encode(PASSWORD), Set.of(role), clock.instant()));
	}

}
