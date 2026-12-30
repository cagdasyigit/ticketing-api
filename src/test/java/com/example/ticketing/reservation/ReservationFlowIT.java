package com.example.ticketing.reservation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.domain.User;
import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.enums.Role;
import com.example.ticketing.service.ReservationService;
import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reservation lifecycle over the real HTTP stack: hold seats, replay the same
 * Idempotency-Key, confirm, cancel, list, expire and the capacity guard on
 * event revisions.
 */
class ReservationFlowIT extends AbstractApiIT {

    private User customer;

    private String organizerToken;

    private String customerToken;

    private String otherCustomerToken;

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() throws Exception {
        saveUser("organizer@example.com", Role.ORGANIZER);
        customer = saveUser("customer@example.com", Role.CUSTOMER);
        saveUser("customer2@example.com", Role.CUSTOMER);

        organizerToken = accessToken("organizer@example.com");
        customerToken = accessToken("customer@example.com");
        otherCustomerToken = accessToken("customer2@example.com");
    }

    @Test
    void bookingHoldsSeatsAndReportsWhatRemainsOnTheEvent() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);

        MvcResult booked = book(eventId, 2, customerToken, "key-1");

        assertThat(booked.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = body(booked);
        String reservationId = body.get("id").asString();
        assertThat(booked.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo("/api/reservations/" + reservationId);
        assertThat(body.get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(body.get("userId").asString()).isEqualTo(customer.getId().toString());
        assertThat(body.get("status").asString()).isEqualTo("PENDING");
        assertThat(body.get("seats").asInt()).isEqualTo(2);
        assertThat(Instant.parse(body.get("expiresAt").asString()))
                .isAfter(Instant.parse(body.get("createdAt").asString()));

        assertThat(seatsAvailable(eventId)).isEqualTo(8);

        // The holder can read the reservation back.
        MvcResult fetched = getAs("/api/reservations/" + reservationId, customerToken);
        assertThat(fetched.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(fetched).get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void replayingTheSameKeyReturnsTheOriginalResponseWithoutHoldingMoreSeats() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        String reservationId = body(book(eventId, 3, customerToken, "key-1")).get("id").asString();

        MvcResult replay = book(eventId, 3, customerToken, "key-1");

        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(replay.getResponse().getContentType()).startsWith("application/json");
        JsonNode body = body(replay);
        assertThat(body.get("id").asString()).isEqualTo(reservationId);
        assertThat(body.get("status").asString()).isEqualTo("PENDING");

        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsAvailable(eventId)).isEqualTo(7);
    }

    @Test
    void reusingAKeyWithADifferentBodyConflicts() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        assertThat(book(eventId, 2, customerToken, "key-1").getResponse().getStatus()).isEqualTo(201);

        MvcResult reuse = book(eventId, 3, customerToken, "key-1");

        assertThat(reuse.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(reuse).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsAvailable(eventId)).isEqualTo(8);
    }

    @Test
    void theSameKeyIsIndependentPerUser() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        assertThat(book(eventId, 2, customerToken, "key-1").getResponse().getStatus()).isEqualTo(201);

        MvcResult other = book(eventId, 2, otherCustomerToken, "key-1");

        assertThat(other.getResponse().getStatus()).isEqualTo(201);
        assertThat(other.getResponse().getHeader("Idempotency-Replayed")).isNull();
        assertThat(reservationRepository.count()).isEqualTo(2);
        assertThat(seatsAvailable(eventId)).isEqualTo(6);
    }

    @Test
    void bookingWithoutAnIdempotencyKeyIsRejected() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);

        MvcResult missing = book(eventId, 2, customerToken, null);

        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(missing.getResponse().getContentType()).isEqualTo("application/problem+json");
        assertThat(body(missing).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(reservationRepository.count()).isZero();
    }

    @Test
    void bookingMoreSeatsThanTheBusinessLimitIsRejected() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);

        MvcResult tooMany = book(eventId, 6, customerToken, "key-1");

        assertThat(tooMany.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(tooMany).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(body(tooMany).get("detail").asString()).contains("between 1 and 5");
        assertThat(seatsAvailable(eventId)).isEqualTo(10);
    }

    @Test
    void zeroSeatsIsAValidationFailure() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);

        MvcResult zero = book(eventId, 0, customerToken, "key-1");

        assertThat(zero.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(zero).get("code").asString()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void bookingBeyondTheRemainingCapacityConflictsAndLeavesTheSeatsAlone() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 3);
        assertThat(book(eventId, 2, customerToken, "key-1").getResponse().getStatus()).isEqualTo(201);

        MvcResult overbooked = book(eventId, 2, otherCustomerToken, "key-2");

        assertThat(overbooked.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(overbooked).get("code").asString()).isEqualTo("INSUFFICIENT_SEATS");
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsAvailable(eventId)).isEqualTo(1);
    }

    @Test
    void anUnpublishedEventCannotBeBooked() throws Exception {
        MvcResult created = postJson("/api/events",
                Map.of("title", "Draft", "venue", "Hall", "startsAt", inDays(7).toString(), "endsAt",
                        inDays(7).plusSeconds(3600).toString(), "capacity", 10),
                organizerToken);
        UUID eventId = UUID.fromString(body(created).get("id").asString());

        MvcResult asCustomer = book(eventId, 1, customerToken, "key-1");
        assertThat(asCustomer.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(asCustomer).get("code").asString()).isEqualTo("EVENT_NOT_FOUND");

        MvcResult asOrganizer = book(eventId, 1, organizerToken, "key-2");
        assertThat(asOrganizer.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(asOrganizer).get("code").asString()).isEqualTo("EVENT_NOT_PUBLISHED");
    }

    @Test
    void confirmingTwiceConflictsAndKeepsTheSeatsHeld() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        String reservationId = body(book(eventId, 2, customerToken, "key-1")).get("id").asString();

        MvcResult confirmed = postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken);

        assertThat(confirmed.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(confirmed).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(seatsAvailable(eventId)).isEqualTo(8);

        MvcResult again = postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("RESERVATION_INVALID_STATE");
    }

    @Test
    void cancellingAHoldReleasesItsSeatsOnce() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        String reservationId = body(book(eventId, 4, customerToken, "key-1")).get("id").asString();
        assertThat(seatsAvailable(eventId)).isEqualTo(6);

        MvcResult cancelled = postWithoutBody("/api/reservations/" + reservationId + "/cancel", customerToken);

        assertThat(cancelled.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(cancelled).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(seatsAvailable(eventId)).isEqualTo(10);

        MvcResult again = postWithoutBody("/api/reservations/" + reservationId + "/cancel", customerToken);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("RESERVATION_INVALID_STATE");
        assertThat(seatsAvailable(eventId)).isEqualTo(10);
    }

    @Test
    void aConfirmedReservationCanNoLongerBeCancelled() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        String reservationId = body(book(eventId, 2, customerToken, "key-1")).get("id").asString();
        assertThat(postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken).getResponse()
                .getStatus()).isEqualTo(200);

        MvcResult cancel = postWithoutBody("/api/reservations/" + reservationId + "/cancel", customerToken);

        assertThat(cancel.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(cancel).get("code").asString()).isEqualTo("RESERVATION_INVALID_STATE");
        assertThat(seatsAvailable(eventId)).isEqualTo(8);
    }

    @Test
    void anExpiredHoldCannotBeConfirmedAndIsReleasedByTheSweep() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        String reservationId = body(book(eventId, 3, customerToken, "key-1")).get("id").asString();
        backdateHold(reservationId);

        MvcResult confirm = postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken);
        assertThat(confirm.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(confirm).get("code").asString()).isEqualTo("RESERVATION_EXPIRED");

        int expired = reservationService.expireOverdueReservations();

        assertThat(expired).isEqualTo(1);
        assertThat(seatsAvailable(eventId)).isEqualTo(10);
        JsonNode fetched = body(getAs("/api/reservations/" + reservationId, customerToken));
        assertThat(fetched.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(auditLogRepository.findAll()).extracting(entry -> entry.getAction())
                .contains(AuditAction.RESERVATION_EXPIRED);
    }

    @Test
    void theOrganizerListsReservationsOfTheirEventAndFiltersByStatus() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        String first = body(book(eventId, 2, customerToken, "key-1")).get("id").asString();
        book(eventId, 1, otherCustomerToken, "key-2");
        postWithoutBody("/api/reservations/" + first + "/confirm", customerToken);

        MvcResult all = getAs("/api/events/" + eventId + "/reservations", organizerToken);
        assertThat(all.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(all).get("totalElements").asLong()).isEqualTo(2);

        MvcResult confirmed = getAs("/api/events/" + eventId + "/reservations?status=CONFIRMED", organizerToken);
        JsonNode page = body(confirmed);
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
        assertThat(page.get("content").get(0).get("id").asString()).isEqualTo(first);
        assertThat(page.get("content").get(0).get("status").asString()).isEqualTo("CONFIRMED");
    }

    @Test
    void publishingARevisionBelowTheReservedSeatsConflicts() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, 10);
        assertThat(book(eventId, 5, customerToken, "key-1").getResponse().getStatus()).isEqualTo(201);
        Instant startsAt = inDays(9);
        assertThat(putJson("/api/events/" + eventId,
                Map.of("title", "Smaller", "venue", "Hall", "startsAt", startsAt.toString(), "endsAt",
                        startsAt.plusSeconds(3600).toString(), "capacity", 4),
                organizerToken).getResponse().getStatus()).isEqualTo(200);

        MvcResult publish = postWithoutBody("/api/events/" + eventId + "/publish", organizerToken);

        assertThat(publish.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(publish).get("code").asString()).isEqualTo("EVENT_CAPACITY_BELOW_RESERVATIONS");
        // The published event is untouched and the rejected revision is still pending.
        JsonNode event = body(getAs("/api/events", organizerToken)).get("content").get(0);
        assertThat(event.get("capacity").asInt()).isEqualTo(10);
        assertThat(event.get("pendingDraft").get("capacity").asInt()).isEqualTo(4);
    }

    private MvcResult book(UUID eventId, int seats, String token, String idempotencyKey) throws Exception {
        return postBooking("/api/events/" + eventId + "/reservations", Map.of("seats", seats), token,
                idempotencyKey);
    }

    private int seatsAvailable(UUID eventId) throws Exception {
        MvcResult result = getAs("/api/events/" + eventId, null);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return body(result).get("seatsAvailable").asInt();
    }

    /**
     * Moves a hold's deadline into the past, as if the clock had advanced past its
     * TTL.
     */
    private void backdateHold(String reservationId) {
        jdbcTemplate.update("update reservations set expires_at = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(3600)), UUID.fromString(reservationId));
    }

}
