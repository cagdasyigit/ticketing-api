package com.example.ticketing.event;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.domain.Event;
import com.example.ticketing.enums.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.seats.SeatMap;
import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Event lifecycle: create → (edit) → publish → revise via draft → publish
 * again, plus
 * validation, error shapes, management listing and the audit trail.
 */
class EventFlowIT extends AbstractApiIT {

    private static final Instant STARTS_AT = inDays(10);

    private static final Instant ENDS_AT = STARTS_AT.plus(Duration.ofHours(3));

    private User organizer;

    private User otherOrganizer;

    private String organizerToken;

    private String otherOrganizerToken;

    private String adminToken;

    private String customerToken;

    @BeforeEach
    void setUp() throws Exception {
        organizer = saveUser("organizer@example.com", Role.ORGANIZER);
        otherOrganizer = saveUser("organizer2@example.com", Role.ORGANIZER);
        saveUser("admin@example.com", Role.ADMIN);
        saveUser("customer@example.com", Role.CUSTOMER);

        organizerToken = accessToken("organizer@example.com");
        otherOrganizerToken = accessToken("organizer2@example.com");
        adminToken = accessToken("admin@example.com");
        customerToken = accessToken("customer@example.com");
    }

    @Test
    void createDraftReturns201WithLocationAndIsVisibleOnlyToOwnerAndAdmin() throws Exception {
        MvcResult created = createEvent(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);

        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = body(created);
        String eventId = body.get("id").asString();
        assertThat(created.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/events/" + eventId);
        assertThat(body.get("ownerId").asString()).isEqualTo(organizer.getId().toString());
        assertThat(body.get("published").asBoolean()).isFalse();
        assertThat(body.get("publishedAt").isNull()).isTrue();
        assertThat(body.get("pendingDraft").isNull()).isTrue();
        assertThat(body.get("version").asInt()).isZero();
        assertThat(body.get("createdAt").asString()).isNotBlank();
        assertThat(body.get("updatedAt").asString()).isEqualTo(body.get("createdAt").asString());

        assertThat(getEvent(eventId, organizerToken).getResponse().getStatus()).isEqualTo(200);
        assertThat(getEvent(eventId, adminToken).getResponse().getStatus()).isEqualTo(200);

        MvcResult stranger = getEvent(eventId, otherOrganizerToken);
        assertThat(stranger.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(stranger).get("code").asString()).isEqualTo("EVENT_NOT_FOUND");
        assertThat(getEvent(eventId, null).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void createRejectsCustomersAndAnonymousCallers() throws Exception {
        MvcResult asCustomer = postJson("/api/events", eventPayload("Concert", "Hall", STARTS_AT, ENDS_AT, 100),
                customerToken);
        MvcResult anonymous = postJson("/api/events", eventPayload("Concert", "Hall", STARTS_AT, ENDS_AT, 100), null);

        assertThat(asCustomer.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(asCustomer).get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void createValidatesThePayload() throws Exception {
        MvcResult blankTitle = postJson("/api/events",
                eventPayload(" ", "Hall", STARTS_AT, ENDS_AT, 100), organizerToken);
        assertThat(blankTitle.getResponse().getStatus()).isEqualTo(400);
        JsonNode validationBody = body(blankTitle);
        assertThat(validationBody.get("code").asString()).isEqualTo("VALIDATION_FAILED");
        List<String> fields = new ArrayList<>();
        validationBody.get("errors").forEach(error -> fields.add(error.get("field").asString()));
        assertThat(fields).contains("title");

        MvcResult invertedRange = postJson("/api/events",
                eventPayload("Concert", "Hall", STARTS_AT, STARTS_AT, 100), organizerToken);
        assertThat(invertedRange.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(invertedRange).get("code").asString()).isEqualTo("INVALID_REQUEST");

        MvcResult pastStart = postJson("/api/events",
                eventPayload("Concert", "Hall", inDays(-2), inDays(-1), 100), organizerToken);
        assertThat(pastStart.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(pastStart).get("detail").asString()).contains("startsAt");
    }

    @Test
    void createWithoutASeatMapUsesTheConfiguredDefaultGrid() throws Exception {
        MvcResult created = postJson("/api/events",
                Map.of("title", "Default grid", "venue", "Hall", "startsAt", STARTS_AT.toString(), "endsAt",
                        ENDS_AT.toString()),
                organizerToken);

        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = body(created);
        // app.reservations.seat-map: rows A-G, 30 seats per row.
        assertThat(body.get("seatMap").get("rows").toString())
                .isEqualTo("[\"A\",\"B\",\"C\",\"D\",\"E\",\"F\",\"G\"]");
        assertThat(body.get("seatMap").get("seatsPerRow").asInt()).isEqualTo(30);
        assertThat(body.get("capacity").asInt()).isEqualTo(210);
        assertThat(body.get("seatsAvailable").asInt()).isEqualTo(210);
    }

    @Test
    void createRejectsAnInvalidSeatMap() throws Exception {
        Map<String, Object> duplicateRows = new LinkedHashMap<>(
                Map.of("title", "Bad grid", "venue", "Hall", "startsAt", STARTS_AT.toString(), "endsAt",
                        ENDS_AT.toString()));
        duplicateRows.put("seatMap", Map.of("rows", List.of("A", "A"), "seatsPerRow", 5));
        MvcResult duplicate = postJson("/api/events", duplicateRows, organizerToken);
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(duplicate).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(body(duplicate).get("detail").asString()).contains("more than once");

        Map<String, Object> zeroSeats = new LinkedHashMap<>(
                Map.of("title", "Bad grid", "venue", "Hall", "startsAt", STARTS_AT.toString(), "endsAt",
                        ENDS_AT.toString()));
        zeroSeats.put("seatMap", Map.of("rows", List.of("A"), "seatsPerRow", 0));
        MvcResult zero = postJson("/api/events", zeroSeats, organizerToken);
        assertThat(zero.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(zero).get("detail").asString()).contains("seatsPerRow");

        Map<String, Object> emptyRows = new LinkedHashMap<>(
                Map.of("title", "Bad grid", "venue", "Hall", "startsAt", STARTS_AT.toString(), "endsAt",
                        ENDS_AT.toString()));
        emptyRows.put("seatMap", Map.of("rows", List.of(), "seatsPerRow", 5));
        MvcResult empty = postJson("/api/events", emptyRows, organizerToken);
        assertThat(empty.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void updatingAnUnpublishedEventEditsItInPlace() throws Exception {
        String eventId = createAndGetId(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);

        MvcResult updated = putJson("/api/events/" + eventId,
                eventPayload("New title", "New Hall", STARTS_AT, ENDS_AT, 250), organizerToken);

        assertThat(updated.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(updated);
        assertThat(body.get("title").asString()).isEqualTo("New title");
        assertThat(body.get("capacity").asInt()).isEqualTo(250);
        assertThat(body.get("seatMap").get("seatsPerRow").asInt()).isEqualTo(250);
        assertThat(body.get("published").asBoolean()).isFalse();
        assertThat(body.get("pendingDraft").isNull()).isTrue();
        assertThat(body.get("version").asLong()).isEqualTo(1);
        assertThat(eventDraftRepository.count()).isZero();
    }

    @Test
    void editingAPublishedEventCreatesAPendingDraftWithoutChangingWhatThePublicSees() throws Exception {
        String eventId = createAndGetId(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);
        assertThat(publish(eventId, organizerToken).getResponse().getStatus()).isEqualTo(200);

        MvcResult edit = putJson("/api/events/" + eventId,
                eventPayload("Revised title", "New Hall", STARTS_AT, ENDS_AT, 250), organizerToken);

        assertThat(edit.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(edit);
        assertThat(body.get("title").asString()).isEqualTo("Concert");
        assertThat(body.get("capacity").asInt()).isEqualTo(100);
        assertThat(body.get("published").asBoolean()).isTrue();
        assertThat(body.get("pendingDraft").get("title").asString()).isEqualTo("Revised title");
        assertThat(body.get("pendingDraft").get("capacity").asInt()).isEqualTo(250);

        // The uniform detail view is unchanged for everyone and never carries the
        // draft.
        MvcResult publicView = getEvent(eventId, null);
        assertThat(publicView.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(publicView).get("title").asString()).isEqualTo("Concert");
        assertThat(body(publicView).has("pendingDraft")).isFalse();

        // The management list is where the owner sees the pending revision.
        JsonNode listed = body(getAs("/api/events", organizerToken));
        assertThat(listed.get("totalElements").asLong()).isEqualTo(1);
        assertThat(listed.get("content").get(0).get("pendingDraft").get("title").asString())
                .isEqualTo("Revised title");
        assertThat(eventDraftRepository.count()).isEqualTo(1);
    }

    @Test
    void publishingAgainAppliesTheDraftAndClearsIt() throws Exception {
        String eventId = createAndGetId(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);
        JsonNode firstPublish = body(publish(eventId, organizerToken));
        assertThat(firstPublish.get("publishedAt").isNull()).isFalse();
        long versionAfterFirstPublish = firstPublish.get("version").asLong();
        putJson("/api/events/" + eventId, eventPayload("Revised title", "New Hall", STARTS_AT, ENDS_AT, 250),
                organizerToken);

        MvcResult secondPublish = publish(eventId, organizerToken);

        assertThat(secondPublish.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(secondPublish);
        assertThat(body.get("title").asString()).isEqualTo("Revised title");
        assertThat(body.get("venue").asString()).isEqualTo("New Hall");
        assertThat(body.get("capacity").asInt()).isEqualTo(250);
        assertThat(body.get("pendingDraft").isNull()).isTrue();
        assertThat(body.get("publishedAt").isNull()).isFalse();
        assertThat(body.get("version").asLong()).isGreaterThan(versionAfterFirstPublish);
        assertThat(eventDraftRepository.count()).isZero();

        MvcResult publicView = getEvent(eventId, null);
        assertThat(body(publicView).get("title").asString()).isEqualTo("Revised title");
    }

    @Test
    void publishingTwiceWithoutADraftConflicts() throws Exception {
        String eventId = createAndGetId(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);
        assertThat(publish(eventId, organizerToken).getResponse().getStatus()).isEqualTo(200);

        MvcResult again = publish(eventId, organizerToken);

        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(again.getResponse().getContentType()).isEqualTo("application/problem+json");
        assertThat(body(again).get("code").asString()).isEqualTo("EVENT_ALREADY_PUBLISHED");
    }

    @Test
    void publishingAnEventThatHasAlreadyStartedIsRejected() throws Exception {
        String eventId = createAndGetId(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);
        Event event = eventRepository.findById(java.util.UUID.fromString(eventId)).orElseThrow();
        event.updateContent("Concert", "Hall", inDays(-2), inDays(-1), new SeatMap(List.of("A"), 100),
                clock.instant());
        eventRepository.save(event);

        MvcResult publish = publish(eventId, organizerToken);

        assertThat(publish.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(publish).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(body(publish).get("detail").asString()).contains("start time");
    }

    @Test
    void managementListIsScopedToTheOrganizerAndIncludesPendingDrafts() throws Exception {
        String published = createAndGetId(organizerToken, "Published", "Hall", STARTS_AT, ENDS_AT, 100);
        publish(published, organizerToken);
        putJson("/api/events/" + published, eventPayload("Published revised", "Hall", STARTS_AT, ENDS_AT, 100),
                organizerToken);
        createAndGetId(organizerToken, "Still a draft", "Hall", STARTS_AT, ENDS_AT, 50);
        createAndGetId(otherOrganizerToken, "Someone else's", "Hall", STARTS_AT, ENDS_AT, 75);

        JsonNode organizerList = body(getAs("/api/events", organizerToken));
        assertThat(organizerList.get("totalElements").asLong()).isEqualTo(2);
        assertThat(organizerList.get("content"))
                .allMatch(item -> item.get("ownerId").asString().equals(organizer.getId().toString()));

        JsonNode adminList = body(getAs("/api/events", adminToken));
        assertThat(adminList.get("totalElements").asLong()).isEqualTo(3);

        JsonNode adminFiltered = body(getAs("/api/events?ownerId=" + otherOrganizer.getId(), adminToken));
        assertThat(adminFiltered.get("totalElements").asLong()).isEqualTo(1);
        assertThat(adminFiltered.get("content").get(0).get("title").asString()).isEqualTo("Someone else's");

        // Only unpublished events can be filtered in: published=true returns just the
        // live one.
        JsonNode draftsOnly = body(getAs("/api/events?published=false", organizerToken));
        assertThat(draftsOnly.get("totalElements").asLong()).isEqualTo(1);
        assertThat(draftsOnly.get("content").get(0).get("title").asString()).isEqualTo("Still a draft");

        MvcResult foreignFilter = getAs("/api/events?ownerId=" + otherOrganizer.getId(), organizerToken);
        assertThat(foreignFilter.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void managementListPagesSortsAndRejectsUnknownSortProperties() throws Exception {
        createAndGetId(organizerToken, "Alpha", "Hall", inDays(5), inDays(5).plusSeconds(3600), 100);
        createAndGetId(organizerToken, "Beta", "Hall", inDays(6), inDays(6).plusSeconds(3600), 300);
        createAndGetId(organizerToken, "Gamma", "Hall", inDays(7), inDays(7).plusSeconds(3600), 200);

        JsonNode firstPage = body(getAs("/api/events?size=2&page=0&sort=capacity,desc", organizerToken));
        assertThat(firstPage.get("content")).hasSize(2);
        assertThat(firstPage.get("page").asInt()).isZero();
        assertThat(firstPage.get("size").asInt()).isEqualTo(2);
        assertThat(firstPage.get("totalElements").asLong()).isEqualTo(3);
        assertThat(firstPage.get("totalPages").asInt()).isEqualTo(2);
        assertThat(firstPage.get("content").get(0).get("title").asString()).isEqualTo("Beta");
        assertThat(firstPage.get("content").get(1).get("title").asString()).isEqualTo("Gamma");

        JsonNode secondPage = body(getAs("/api/events?size=2&page=1&sort=capacity,desc", organizerToken));
        assertThat(secondPage.get("content")).hasSize(1);
        assertThat(secondPage.get("content").get(0).get("title").asString()).isEqualTo("Alpha");

        // Default sort is updatedAt desc; q filters on title/venue.
        assertThat(body(getAs("/api/events?q=bet", organizerToken)).get("totalElements").asLong()).isEqualTo(1);

        MvcResult badSort = getAs("/api/events?sort=ownerId", organizerToken);
        assertThat(badSort.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(badSort).get("detail").asString()).contains("Unsupported sort property");
    }

    @Test
    void auditTrailRecordsTheEventLifecycle() throws Exception {
        String eventId = createAndGetId(organizerToken, "Concert", "Hall", STARTS_AT, ENDS_AT, 100);
        publish(eventId, organizerToken);
        putJson("/api/events/" + eventId, eventPayload("Revised", "Hall", STARTS_AT, ENDS_AT, 100), organizerToken);
        publish(eventId, organizerToken);

        var created = auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.EVENT_CREATED);
        var updated = auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.EVENT_UPDATED);
        var published = auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.EVENT_PUBLISHED);

        assertThat(created).hasSize(1);
        assertThat(created.get(0).getActorId()).isEqualTo(organizer.getId());
        assertThat(created.get(0).getResourceType()).isEqualTo("EVENT");
        assertThat(created.get(0).getResourceId()).isEqualTo(eventId);
        assertThat(updated).hasSize(1);
        assertThat(published).hasSize(2);
        assertThat(published).allMatch(entry -> entry.getActorId().equals(organizer.getId()));
    }

    private MvcResult createEvent(String token, String title, String venue, Instant startsAt, Instant endsAt,
            int capacity) throws Exception {
        return postJson("/api/events", eventPayload(title, venue, startsAt, endsAt, capacity), token);
    }

    private String createAndGetId(String token, String title, String venue, Instant startsAt, Instant endsAt,
            int capacity) throws Exception {
        MvcResult created = createEvent(token, title, venue, startsAt, endsAt, capacity);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String id = body(created).get("id").asString();
        // Isolate ids from each other and keep assertions in this class readable.
        return id;
    }

    private MvcResult publish(String eventId, String token) throws Exception {
        return postWithoutBody("/api/events/" + eventId + "/publish", token);
    }

    private MvcResult getEvent(String eventId, String token) throws Exception {
        return getAs("/api/events/" + eventId, token);
    }

    private static Map<String, Object> eventPayload(String title, String venue, Instant startsAt, Instant endsAt,
            int capacity) {
        return Map.of("title", title, "venue", venue, "startsAt", startsAt.toString(), "endsAt", endsAt.toString(),
                "seatMap", Map.of("rows", List.of("A"), "seatsPerRow", capacity));
    }

}
