package com.example.ticketing.support;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.ticketing.enums.Role;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Shared fixture for the MockMvc integration tests: database reset, user
 * seeding with a known
 * password, token acquisition through the real login endpoint and small request
 * helpers.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractApiIT {

    protected static final String PASSWORD = "Password123!";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JsonMapper jsonMapper;

    @Autowired
    protected UserRepository userRepository;

    @Autowired
    protected RefreshTokenRepository refreshTokenRepository;

    @Autowired
    protected AuditLogRepository auditLogRepository;

    @Autowired
    protected EventRepository eventRepository;

    @Autowired
    protected EventDraftRepository eventDraftRepository;

    @Autowired
    protected ReservationRepository reservationRepository;

    @Autowired
    protected IdempotencyKeyRepository idempotencyKeyRepository;

    @Autowired
    protected PasswordEncoder passwordEncoder;

    @Autowired
    protected Clock clock;

    @BeforeEach
    protected void resetDatabase() {
        idempotencyKeyRepository.deleteAll();
        reservationRepository.deleteAll();
        eventDraftRepository.deleteAll();
        eventRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        auditLogRepository.deleteAll();
        userRepository.deleteAll();
    }

    protected User saveUser(String email, Role role) {
        return userRepository.save(User.register(email, passwordEncoder.encode(PASSWORD), Set.of(role),
                clock.instant()));
    }

    protected String accessToken(String email) throws Exception {
        MvcResult result = mockMvc
                .perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return body(result).get("accessToken").asString();
    }

    protected MvcResult postJson(String path, Object payload, String bearerToken) throws Exception {
        return perform(post(path), payload, bearerToken);
    }

    protected MvcResult putJson(String path, Object payload, String bearerToken) throws Exception {
        return perform(put(path), payload, bearerToken);
    }

    protected MvcResult postWithoutBody(String path, String bearerToken) throws Exception {
        MockHttpServletRequestBuilder request = post(path);
        if (bearerToken != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
        }
        return mockMvc.perform(request).andReturn();
    }

    protected MvcResult getAs(String path, String bearerToken) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (bearerToken != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
        }
        return mockMvc.perform(request).andReturn();
    }

    /**
     * POST that carries the Idempotency-Key header required by the booking
     * endpoint.
     */
    protected MvcResult postBooking(String path, Object payload, @Nullable String bearerToken,
            @Nullable String idempotencyKey) throws Exception {
        MockHttpServletRequestBuilder request = post(path);
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return perform(request, payload, bearerToken);
    }

    /**
     * Creates an event with an explicit seat grid (rows x seatsPerRow) as the given
     * organizer and publishes it, returning its id.
     */
    protected UUID createPublishedEvent(String organizerToken, List<String> rows, int seatsPerRow) throws Exception {
        return createPublishedEvent(organizerToken, Map.of("rows", rows, "seatsPerRow", seatsPerRow));
    }

    /**
     * Creates and publishes an event that uses the configured default seat grid.
     */
    protected UUID createPublishedEvent(String organizerToken) throws Exception {
        return createPublishedEvent(organizerToken, null);
    }

    private UUID createPublishedEvent(String organizerToken, @Nullable Map<String, Object> seatMap)
            throws Exception {
        Instant startsAt = inDays(7);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", "Reservation Test Event");
        payload.put("venue", "Main Hall");
        payload.put("startsAt", startsAt.toString());
        payload.put("endsAt", startsAt.plusSeconds(7200).toString());
        if (seatMap != null) {
            payload.put("seatMap", seatMap);
        }
        MvcResult created = postJson("/api/events", payload, organizerToken);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        UUID eventId = UUID.fromString(body(created).get("id").asString());
        MvcResult published = postWithoutBody("/api/events/" + eventId + "/publish", organizerToken);
        assertThat(published.getResponse().getStatus()).isEqualTo(200);
        return eventId;
    }

    protected JsonNode body(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    private MvcResult perform(MockHttpServletRequestBuilder request, Object payload, String bearerToken)
            throws Exception {
        request.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(payload));
        if (bearerToken != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
        }
        return mockMvc.perform(request).andReturn();
    }

    protected static Instant inDays(int days) {
        return Instant.now().plusSeconds(days * 86_400L).truncatedTo(ChronoUnit.SECONDS);
    }

}
