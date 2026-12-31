package com.example.ticketing.security;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.enums.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Role-based access matrix for event endpoints: who may create, edit, publish,
 * list and read,
 * and how drafts are hidden from everybody but the owner and admins.
 */
class EventSecurityIT extends AbstractApiIT {

    private static final Instant STARTS_AT = inDays(10);

    private static final Instant ENDS_AT = STARTS_AT.plus(Duration.ofHours(2));

    private User organizerA;

    private User organizerB;

    private String tokenA;

    private String tokenB;

    private String adminToken;

    private String customerToken;

    @BeforeEach
    void setUp() throws Exception {
        organizerA = saveUser("organizer-a@example.com", Role.ORGANIZER);
        organizerB = saveUser("organizer-b@example.com", Role.ORGANIZER);
        saveUser("admin@example.com", Role.ADMIN);
        saveUser("customer@example.com", Role.CUSTOMER);

        tokenA = accessToken("organizer-a@example.com");
        tokenB = accessToken("organizer-b@example.com");
        adminToken = accessToken("admin@example.com");
        customerToken = accessToken("customer@example.com");
    }

    @Test
    void customerCannotCreateOrListEvents() throws Exception {
        MvcResult create = postJson("/api/events", payload("Concert"), customerToken);
        MvcResult list = getAs("/api/events", customerToken);

        assertThat(create.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(create).get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(list.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void anonymousCannotCreateListOrPublish() throws Exception {
        String eventId = createEvent(tokenA, "Concert");

        assertThat(postJson("/api/events", payload("Concert"), null).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs("/api/events", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(postWithoutBody("/api/events/" + eventId + "/publish", null).getResponse().getStatus())
                .isEqualTo(401);
        assertThat(putJson("/api/events/" + eventId, payload("Hijack"), null).getResponse().getStatus())
                .isEqualTo(401);
    }

    @Test
    void organizerCannotEditOrPublishAnotherOrganizersEvent() throws Exception {
        String eventId = createEvent(tokenA, "Concert");
        assertThat(postWithoutBody("/api/events/" + eventId + "/publish", tokenA).getResponse().getStatus())
                .isEqualTo(200);

        MvcResult edit = putJson("/api/events/" + eventId, payload("Hijacked"), tokenB);
        MvcResult publish = postWithoutBody("/api/events/" + eventId + "/publish", tokenB);

        assertThat(edit.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(edit).get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(publish.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void organizerCannotSeeAnotherOrganizersDraft() throws Exception {
        String eventId = createEvent(tokenA, "Concert");

        MvcResult owner = getAs("/api/events/" + eventId, tokenA);
        MvcResult stranger = getAs("/api/events/" + eventId, tokenB);
        MvcResult anonymous = getAs("/api/events/" + eventId, null);

        assertThat(owner.getResponse().getStatus()).isEqualTo(200);
        assertThat(stranger.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(stranger).get("code").asString()).isEqualTo("EVENT_NOT_FOUND");
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void publishedEventsAreReadableByEveryone() throws Exception {
        String eventId = createEvent(tokenA, "Concert");
        postWithoutBody("/api/events/" + eventId + "/publish", tokenA);

        assertThat(getAs("/api/events/" + eventId, tokenB).getResponse().getStatus()).isEqualTo(200);
        assertThat(getAs("/api/events/" + eventId, customerToken).getResponse().getStatus()).isEqualTo(200);
        assertThat(getAs("/api/events/" + eventId, null).getResponse().getStatus()).isEqualTo(200);
        JsonNode publicSearch = body(getAs("/api/events/public?q=con", null));
        assertThat(publicSearch.get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    void adminCanEditAndPublishAnyEvent() throws Exception {
        String eventId = createEvent(tokenA, "Concert");

        MvcResult edit = putJson("/api/events/" + eventId, payload("Admin edit"), adminToken);
        MvcResult publish = postWithoutBody("/api/events/" + eventId + "/publish", adminToken);

        assertThat(edit.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(edit).get("title").asString()).isEqualTo("Admin edit");
        assertThat(publish.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(publish).get("published").asBoolean()).isTrue();
    }

    @Test
    void organizerListIsScopedToSelfAndForeignOwnerFilterIsDenied() throws Exception {
        createEvent(tokenA, "A's event");
        createEvent(tokenB, "B's event");

        JsonNode ownList = body(getAs("/api/events", tokenA));
        assertThat(ownList.get("totalElements").asLong()).isEqualTo(1);
        assertThat(ownList.get("content").get(0).get("ownerId").asString()).isEqualTo(organizerA.getId().toString());

        MvcResult foreignFilter = getAs("/api/events?ownerId=" + organizerB.getId(), tokenA);
        assertThat(foreignFilter.getResponse().getStatus()).isEqualTo(403);

        JsonNode adminList = body(getAs("/api/events", adminToken));
        assertThat(adminList.get("totalElements").asLong()).isEqualTo(2);

        JsonNode adminFiltered = body(getAs("/api/events?ownerId=" + organizerB.getId(), adminToken));
        assertThat(adminFiltered.get("totalElements").asLong()).isEqualTo(1);
    }

    private String createEvent(String token, String title) throws Exception {
        MvcResult created = postJson("/api/events", payload(title), token);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        return body(created).get("id").asString();
    }

    private static Map<String, Object> payload(String title) {
        return Map.of("title", title, "venue", "Hall", "startsAt", STARTS_AT.toString(), "endsAt", ENDS_AT.toString(),
                "seatMap", Map.of("rows", List.of("A"), "seatsPerRow", 100));
    }

}
