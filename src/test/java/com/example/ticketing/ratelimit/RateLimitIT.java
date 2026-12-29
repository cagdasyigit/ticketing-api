package com.example.ticketing.ratelimit;

import java.util.Map;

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
import com.example.ticketing.repository.AuditLogRepository;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.UserRepository;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Drives the login limiter with a 3-request burst so exhaustion is observable.
 * Burst and audit
 * assertions live in one test on purpose: the limiter holds per-context state
 * and would
 * otherwise leak between test methods.
 */
@SpringBootTest(properties = "app.security.rate-limit.rules.login.capacity=3")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RateLimitIT {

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

	@BeforeEach
	void resetDatabase() {
		eventDraftRepository.deleteAll();
		eventRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		userRepository.deleteAll();
		auditLogRepository.deleteAll();
	}

	@Test
	void loginIsThrottledAfterTheBurstAndThrottledRequestsAreNotAudited() throws Exception {
		for (int attempt = 1; attempt <= 3; attempt++) {
			MvcResult result = loginAttempt();
			assertThat(result.getResponse().getStatus()).as("attempt %d", attempt).isEqualTo(401);
		}

		MvcResult throttled = loginAttempt();

		assertThat(throttled.getResponse().getStatus()).isEqualTo(429);
		assertThat(throttled.getResponse().getContentType()).isEqualTo("application/problem+json");
		assertThat(jsonMapper.readTree(throttled.getResponse().getContentAsString()).get("code").asString())
				.isEqualTo("RATE_LIMIT_EXCEEDED");
		String retryAfter = throttled.getResponse().getHeader(HttpHeaders.RETRY_AFTER);
		assertThat(retryAfter).isNotNull();
		// 1 token at 3 tokens per hour (the period comes from the base config) = 1200s.
		assertThat(Long.parseLong(retryAfter)).isBetween(1L, 3600L);

		// A second throttled call stays throttled and still adds no audit row, so only
		// the
		// three requests that actually reached the authentication check were audited.
		assertThat(loginAttempt().getResponse().getStatus()).isEqualTo(429);
		assertThat(auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.LOGIN_FAILED)).hasSize(3);
	}

	private MvcResult loginAttempt() throws Exception {
		return mockMvc
				.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content(jsonMapper
								.writeValueAsString(Map.of("email", "nobody@example.com", "password", "Wrong123!"))))
				.andReturn();
	}

}
