package com.example.ticketing.event;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.ticketing.enums.Role;
import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Public discovery: no token required, published events only, window on
 * startsAt, case
 * insensitive title/venue search with literal LIKE wildcards, paging and sort
 * whitelist.
 */
class EventDiscoveryIT extends AbstractApiIT {

    private static final Instant T1 = inDays(5);

    private static final Instant T2 = inDays(6);

    private static final Instant T3 = inDays(7);

    private String organizerToken;

    @BeforeEach
    void setUp() throws Exception {
        saveUser("organizer@example.com", Role.ORGANIZER);
        organizerToken = accessToken("organizer@example.com");
    }

    @Test
    void returnsOnlyPublishedEventsInStartOrderWithoutAToken() throws Exception {
        publishEvent("Jazz Night", "Blue Hall", T1, 100);
        publishEvent("Rock Festival", "Jazz Corner", T2, 300);
        publishEvent("Tech Talk", "Conference Center", T3, 50);
        createDraft("Secret Draft", "Blue Hall", T2, 100);

        MvcResult result = getAs("/api/events/public", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(result);
        assertThat(body.get("totalElements").asLong()).isEqualTo(3);
        assertThat(body.get("content").get(0).get("title").asString()).isEqualTo("Jazz Night");
        assertThat(body.get("content").get(1).get("title").asString()).isEqualTo("Rock Festival");
        assertThat(body.get("content").get(2).get("title").asString()).isEqualTo("Tech Talk");
        assertThat(body.get("content")).noneMatch(item -> item.get("title").asString().equals("Secret Draft"));
        // The public view never carries management-only fields.
        assertThat(body.get("content").get(0).has("pendingDraft")).isFalse();
    }

    @Test
    void filtersByAnInclusiveStartsAtWindow() throws Exception {
        publishEvent("Jazz Night", "Blue Hall", T1, 100);
        publishEvent("Rock Festival", "Jazz Corner", T2, 300);
        publishEvent("Tech Talk", "Conference Center", T3, 50);

        JsonNode exact = body(publicSearch(Map.of("from", T2.toString(), "to", T2.toString())));
        assertThat(exact.get("totalElements").asLong()).isEqualTo(1);
        assertThat(exact.get("content").get(0).get("title").asString()).isEqualTo("Rock Festival");

        assertThat(body(publicSearch(Map.of("from", T2.toString()))).get("totalElements").asLong()).isEqualTo(2);
        assertThat(body(publicSearch(Map.of("to", T1.toString()))).get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    void rejectsAnInvertedWindow() throws Exception {
        MvcResult result = publicSearch(Map.of("from", T3.toString(), "to", T1.toString()));

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(result).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(body(result).get("detail").asString()).contains("from");
    }

    @Test
    void searchesTitleAndVenueCaseInsensitively() throws Exception {
        publishEvent("Jazz Night", "Blue Hall", T1, 100);
        publishEvent("Rock Festival", "Jazz Corner", T2, 300);
        publishEvent("Tech Talk", "Conference Center", T3, 50);

        JsonNode lower = body(publicSearch(Map.of("q", "jazz")));
        assertThat(lower.get("totalElements").asLong()).isEqualTo(2);

        JsonNode upper = body(publicSearch(Map.of("q", "JAZZ")));
        assertThat(upper.get("totalElements").asLong()).isEqualTo(2);

        JsonNode venueOnly = body(publicSearch(Map.of("q", "conference")));
        assertThat(venueOnly.get("totalElements").asLong()).isEqualTo(1);
        assertThat(venueOnly.get("content").get(0).get("title").asString()).isEqualTo("Tech Talk");
    }

    @Test
    void treatsLikeWildcardsInTheQueryLiterally() throws Exception {
        publishEvent("100% Live", "Hall A_B", T1, 100);
        publishEvent("Alpha", "Main Hall", T2, 100);

        JsonNode percent = body(publicSearch(Map.of("q", "%")));
        assertThat(percent.get("totalElements").asLong()).isEqualTo(1);
        assertThat(percent.get("content").get(0).get("title").asString()).isEqualTo("100% Live");

        JsonNode underscore = body(publicSearch(Map.of("q", "_")));
        assertThat(underscore.get("totalElements").asLong()).isEqualTo(1);
        assertThat(underscore.get("content").get(0).get("title").asString()).isEqualTo("100% Live");
    }

    @Test
    void sortsByAllowedPropertiesAndRejectsOthers() throws Exception {
        publishEvent("Jazz Night", "Blue Hall", T1, 100);
        publishEvent("Rock Festival", "Jazz Corner", T2, 300);
        publishEvent("Tech Talk", "Conference Center", T3, 50);

        JsonNode byCapacity = body(publicSearch(Map.of("sort", "capacity,desc")));
        assertThat(byCapacity.get("content").get(0).get("title").asString()).isEqualTo("Rock Festival");
        assertThat(byCapacity.get("content").get(1).get("title").asString()).isEqualTo("Jazz Night");
        assertThat(byCapacity.get("content").get(2).get("title").asString()).isEqualTo("Tech Talk");

        MvcResult rejected = publicSearch(Map.of("sort", "ownerId"));
        assertThat(rejected.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(rejected).get("detail").asString()).contains("Unsupported sort property");
    }

    @Test
    void returnsThePaginationEnvelope() throws Exception {
        publishEvent("Jazz Night", "Blue Hall", T1, 100);
        publishEvent("Rock Festival", "Jazz Corner", T2, 300);
        publishEvent("Tech Talk", "Conference Center", T3, 50);

        JsonNode page0 = body(publicSearch(Map.of("size", "2", "page", "0")));
        assertThat(page0.get("content")).hasSize(2);
        assertThat(page0.get("page").asInt()).isZero();
        assertThat(page0.get("size").asInt()).isEqualTo(2);
        assertThat(page0.get("totalElements").asLong()).isEqualTo(3);
        assertThat(page0.get("totalPages").asInt()).isEqualTo(2);

        JsonNode page1 = body(publicSearch(Map.of("size", "2", "page", "1")));
        assertThat(page1.get("content")).hasSize(1);
        assertThat(page1.get("content").get(0).get("title").asString()).isEqualTo("Tech Talk");
    }

    private void publishEvent(String title, String venue, Instant startsAt, int capacity) throws Exception {
        String id = createDraft(title, venue, startsAt, capacity);
        MvcResult publish = postWithoutBody("/api/events/" + id + "/publish", organizerToken);
        assertThat(publish.getResponse().getStatus()).isEqualTo(200);
    }

    private String createDraft(String title, String venue, Instant startsAt, int capacity) throws Exception {
        MvcResult created = postJson("/api/events",
                Map.of("title", title, "venue", venue, "startsAt", startsAt.toString(),
                        "endsAt", startsAt.plusSeconds(7200).toString(), "seatMap",
                        Map.of("rows", List.of("A"), "seatsPerRow", capacity)),
                organizerToken);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        return body(created).get("id").asString();
    }

    private MvcResult publicSearch(Map<String, String> params) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/events/public");
        params.forEach(request::param);
        return mockMvc.perform(request).andReturn();
    }

}
