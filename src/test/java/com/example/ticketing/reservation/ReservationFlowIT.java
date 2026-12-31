package com.example.ticketing.reservation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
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
 * Reservation lifecycle over the real HTTP stack: hold seat numbers, replay the
 * same Idempotency-Key, confirm, cancel, list, expire, the seat map view and
 * the
 * layout guard on event revisions.
 */
class ReservationFlowIT extends AbstractApiIT {

    private static final List<String> ROW_A = List.of("A");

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
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);

        MvcResult booked = book(eventId, List.of("A1", "A2"), customerToken, "key-1");

        assertThat(booked.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = body(booked);
        String reservationId = body.get("id").asString();
        assertThat(booked.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo("/api/reservations/" + reservationId);
        assertThat(body.get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(body.get("userId").asString()).isEqualTo(customer.getId().toString());
        assertThat(body.get("status").asString()).isEqualTo("PENDING");
        assertThat(body.get("seats").asInt()).isEqualTo(2);
        assertThat(body.get("seatNumbers").toString()).isEqualTo("[\"A1\",\"A2\"]");
        assertThat(Instant.parse(body.get("expiresAt").asString()))
                .isAfter(Instant.parse(body.get("createdAt").asString()));

        assertThat(seatsAvailable(eventId)).isEqualTo(8);

        // The holder can read the reservation back, and the seats come along.
        MvcResult fetched = getAs("/api/reservations/" + reservationId, customerToken);
        assertThat(fetched.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(fetched).get("status").asString()).isEqualTo("PENDING");
        assertThat(body(fetched).get("seatNumbers").toString()).isEqualTo("[\"A1\",\"A2\"]");
    }

    @Test
    void replayingTheSameKeyReturnsTheOriginalResponseWithoutHoldingMoreSeats() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        String reservationId = body(book(eventId, List.of("A1", "A2", "A3"), customerToken, "key-1")).get("id")
                .asString();

        MvcResult replay = book(eventId, List.of("A1", "A2", "A3"), customerToken, "key-1");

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
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        assertThat(book(eventId, List.of("A1", "A2"), customerToken, "key-1").getResponse().getStatus())
                .isEqualTo(201);

        MvcResult reuse = book(eventId, List.of("A1", "A3"), customerToken, "key-1");

        assertThat(reuse.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(reuse).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsAvailable(eventId)).isEqualTo(8);
    }

    @Test
    void theSameKeyIsIndependentPerUser() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        assertThat(book(eventId, List.of("A1", "A2"), customerToken, "key-1").getResponse().getStatus())
                .isEqualTo(201);

        MvcResult other = book(eventId, List.of("A3", "A4"), otherCustomerToken, "key-1");

        assertThat(other.getResponse().getStatus()).isEqualTo(201);
        assertThat(other.getResponse().getHeader("Idempotency-Replayed")).isNull();
        assertThat(reservationRepository.count()).isEqualTo(2);
        assertThat(seatsAvailable(eventId)).isEqualTo(6);
    }

    @Test
    void bookingWithoutAnIdempotencyKeyIsRejected() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);

        MvcResult missing = book(eventId, List.of("A1"), customerToken, null);

        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(missing.getResponse().getContentType()).isEqualTo("application/problem+json");
        assertThat(body(missing).get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(reservationRepository.count()).isZero();
    }

    @Test
    void bookingMoreSeatsThanTheBusinessLimitIsRejected() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);

        MvcResult tooMany = book(eventId, List.of("A1", "A2", "A3", "A4", "A5", "A6"), customerToken, "key-1");

        assertThat(tooMany.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(tooMany).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(body(tooMany).get("detail").asString()).contains("at most 5 seats");
        assertThat(seatsAvailable(eventId)).isEqualTo(10);
    }

    @Test
    void anEmptySeatListIsAValidationFailure() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);

        MvcResult empty = book(eventId, List.of(), customerToken, "key-1");

        assertThat(empty.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(empty).get("code").asString()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void unknownDuplicateAndMalformedSeatsAreRejected() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);

        MvcResult unknown = book(eventId, List.of("B1"), customerToken, "key-1");
        assertThat(unknown.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(unknown).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(body(unknown).get("detail").asString()).contains("B1");

        MvcResult tooFar = book(eventId, List.of("A11"), customerToken, "key-2");
        assertThat(tooFar.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(tooFar).get("detail").asString()).contains("A11");

        MvcResult duplicate = book(eventId, List.of("A1", "A1"), customerToken, "key-3");
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(duplicate).get("detail").asString()).contains("more than once");

        MvcResult malformed = book(eventId, List.of("ZZZZZ1"), customerToken, "key-4");
        assertThat(malformed.getResponse().getStatus()).isEqualTo(400);
        assertThat(reservationRepository.count()).isZero();
    }

    @Test
    void seatNumbersAreNormalisedSoLowerCaseSelectsTheSameSeat() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);

        MvcResult booked = book(eventId, List.of(" a3 "), customerToken, "key-1");

        assertThat(booked.getResponse().getStatus()).isEqualTo(201);
        assertThat(body(booked).get("seatNumbers").toString()).isEqualTo("[\"A3\"]");
        assertThat(seatsAvailable(eventId)).isEqualTo(9);
    }

    @Test
    void bookingASeatThatIsAlreadyHeldConflictsAndNamesTheSeat() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        assertThat(book(eventId, List.of("A1", "A2"), customerToken, "key-1").getResponse().getStatus())
                .isEqualTo(201);

        MvcResult conflict = book(eventId, List.of("A2", "A3"), otherCustomerToken, "key-2");

        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        assertThat(conflict.getResponse().getContentType()).isEqualTo("application/problem+json");
        JsonNode problem = body(conflict);
        assertThat(problem.get("code").asString()).isEqualTo("SEAT_UNAVAILABLE");
        assertThat(problem.get("unavailableSeats").toString()).isEqualTo("[\"A2\"]");
        // All-or-nothing: A3 stays free, nothing of the losing attempt survives.
        assertThat(reservationRepository.count()).isEqualTo(1);
        assertThat(seatsAvailable(eventId)).isEqualTo(8);
    }

    @Test
    void anUnpublishedEventCannotBeBooked() throws Exception {
        MvcResult created = postJson("/api/events",
                Map.of("title", "Draft", "venue", "Hall", "startsAt", inDays(7).toString(), "endsAt",
                        inDays(7).plusSeconds(3600).toString(), "seatMap",
                        Map.of("rows", ROW_A, "seatsPerRow", 10)),
                organizerToken);
        UUID eventId = UUID.fromString(body(created).get("id").asString());

        MvcResult asCustomer = book(eventId, List.of("A1"), customerToken, "key-1");
        assertThat(asCustomer.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(asCustomer).get("code").asString()).isEqualTo("EVENT_NOT_FOUND");

        MvcResult asOrganizer = book(eventId, List.of("A1"), organizerToken, "key-2");
        assertThat(asOrganizer.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(asOrganizer).get("code").asString()).isEqualTo("EVENT_NOT_PUBLISHED");
    }

    @Test
    void confirmingTwiceConflictsAndKeepsTheSeatsHeld() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        String reservationId = body(book(eventId, List.of("A1", "A2"), customerToken, "key-1")).get("id")
                .asString();

        MvcResult confirmed = postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken);

        assertThat(confirmed.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(confirmed).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(seatsAvailable(eventId)).isEqualTo(8);

        MvcResult again = postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("RESERVATION_INVALID_STATE");
    }

    @Test
    void cancellingAHoldReleasesItsSeatsSoTheyCanBeBookedAgain() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        String reservationId = body(book(eventId, List.of("A1", "A2", "A3", "A4"), customerToken, "key-1"))
                .get("id").asString();
        assertThat(seatsAvailable(eventId)).isEqualTo(6);

        MvcResult cancelled = postWithoutBody("/api/reservations/" + reservationId + "/cancel", customerToken);

        assertThat(cancelled.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(cancelled).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(body(cancelled).get("seatNumbers").toString()).isEqualTo("[\"A1\",\"A2\",\"A3\",\"A4\"]");
        assertThat(seatsAvailable(eventId)).isEqualTo(10);

        MvcResult again = postWithoutBody("/api/reservations/" + reservationId + "/cancel", customerToken);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("RESERVATION_INVALID_STATE");
        assertThat(seatsAvailable(eventId)).isEqualTo(10);

        // The released seats are bookable again.
        assertThat(book(eventId, List.of("A1", "A2"), otherCustomerToken, "key-2").getResponse().getStatus())
                .isEqualTo(201);
        assertThat(seatsAvailable(eventId)).isEqualTo(8);
    }

    @Test
    void aConfirmedReservationCanNoLongerBeCancelled() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        String reservationId = body(book(eventId, List.of("A1", "A2"), customerToken, "key-1")).get("id")
                .asString();
        assertThat(postWithoutBody("/api/reservations/" + reservationId + "/confirm", customerToken).getResponse()
                .getStatus()).isEqualTo(200);

        MvcResult cancel = postWithoutBody("/api/reservations/" + reservationId + "/cancel", customerToken);

        assertThat(cancel.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(cancel).get("code").asString()).isEqualTo("RESERVATION_INVALID_STATE");
        assertThat(seatsAvailable(eventId)).isEqualTo(8);
    }

    @Test
    void anExpiredHoldCannotBeConfirmedAndIsReleasedByTheSweep() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        String reservationId = body(book(eventId, List.of("A1", "A2", "A3"), customerToken, "key-1")).get("id")
                .asString();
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
        // The sweep freed the seats.
        assertThat(book(eventId, List.of("A1"), otherCustomerToken, "key-2").getResponse().getStatus())
                .isEqualTo(201);
    }

    @Test
    void theOrganizerListsReservationsOfTheirEventAndFiltersByStatus() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        String first = body(book(eventId, List.of("A1", "A2"), customerToken, "key-1")).get("id").asString();
        book(eventId, List.of("A3"), otherCustomerToken, "key-2");
        postWithoutBody("/api/reservations/" + first + "/confirm", customerToken);

        MvcResult all = getAs("/api/events/" + eventId + "/reservations", organizerToken);
        assertThat(all.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(all).get("totalElements").asLong()).isEqualTo(2);

        MvcResult confirmed = getAs("/api/events/" + eventId + "/reservations?status=CONFIRMED", organizerToken);
        JsonNode page = body(confirmed);
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
        assertThat(page.get("content").get(0).get("id").asString()).isEqualTo(first);
        assertThat(page.get("content").get(0).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(page.get("content").get(0).get("seatNumbers").toString()).isEqualTo("[\"A1\",\"A2\"]");
    }

    @Test
    void theSeatMapReportsEverySeatWithItsStatus() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, List.of("A", "B"), 5);
        String confirmed = body(book(eventId, List.of("A1"), customerToken, "key-1")).get("id").asString();
        postWithoutBody("/api/reservations/" + confirmed + "/confirm", customerToken);
        book(eventId, List.of("A2"), customerToken, "key-2");
        book(eventId, List.of("B4"), otherCustomerToken, "key-3");

        MvcResult result = getAs("/api/events/" + eventId + "/seats", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode map = body(result);
        assertThat(map.get("rows").toString()).isEqualTo("[\"A\",\"B\"]");
        assertThat(map.get("seatsPerRow").asInt()).isEqualTo(5);
        assertThat(map.get("capacity").asInt()).isEqualTo(10);
        assertThat(map.get("seatsAvailable").asInt()).isEqualTo(7);
        assertThat(map.get("seats")).hasSize(10);
        assertThat(statusOf(map, "A1")).isEqualTo("CONFIRMED");
        assertThat(statusOf(map, "A2")).isEqualTo("HELD");
        assertThat(statusOf(map, "B4")).isEqualTo("HELD");
        assertThat(statusOf(map, "A3")).isEqualTo("AVAILABLE");
        assertThat(statusOf(map, "B5")).isEqualTo("AVAILABLE");

        // One row on request; the totals still describe the whole event.
        JsonNode oneRow = body(getAs("/api/events/" + eventId + "/seats?row=b", null));
        assertThat(oneRow.get("seats")).hasSize(5);
        assertThat(oneRow.get("seats").get(0).get("seatNo").asString()).isEqualTo("B1");
        assertThat(oneRow.get("seatsAvailable").asInt()).isEqualTo(7);

        MvcResult unknownRow = getAs("/api/events/" + eventId + "/seats?row=Z", null);
        assertThat(unknownRow.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(unknownRow).get("code").asString()).isEqualTo("INVALID_REQUEST");
    }

    @Test
    void theSeatMapOfAnUnpublishedEventIsHiddenFromStrangers() throws Exception {
        MvcResult created = postJson("/api/events",
                Map.of("title", "Draft", "venue", "Hall", "startsAt", inDays(7).toString(), "endsAt",
                        inDays(7).plusSeconds(3600).toString(), "seatMap",
                        Map.of("rows", ROW_A, "seatsPerRow", 4)),
                organizerToken);
        UUID eventId = UUID.fromString(body(created).get("id").asString());

        assertThat(getAs("/api/events/" + eventId + "/seats", null).getResponse().getStatus()).isEqualTo(404);
        assertThat(getAs("/api/events/" + eventId + "/seats", customerToken).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(getAs("/api/events/" + eventId + "/seats", organizerToken).getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    void publishingARevisionThatDropsAHeldSeatConflicts() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 10);
        assertThat(book(eventId, List.of("A1", "A2", "A3", "A4", "A5"), customerToken, "key-1").getResponse()
                .getStatus()).isEqualTo(201);
        Instant startsAt = inDays(9);
        assertThat(putJson("/api/events/" + eventId,
                Map.of("title", "Smaller", "venue", "Hall", "startsAt", startsAt.toString(), "endsAt",
                        startsAt.plusSeconds(3600).toString(), "seatMap",
                        Map.of("rows", ROW_A, "seatsPerRow", 4)),
                organizerToken).getResponse().getStatus()).isEqualTo(200);

        MvcResult publish = postWithoutBody("/api/events/" + eventId + "/publish", organizerToken);

        assertThat(publish.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(publish).get("code").asString()).isEqualTo("SEAT_LAYOUT_CONFLICT");
        assertThat(body(publish).get("detail").asString()).contains("A5");
        // The published event is untouched and the rejected revision is still pending.
        JsonNode event = body(getAs("/api/events", organizerToken)).get("content").get(0);
        assertThat(event.get("capacity").asInt()).isEqualTo(10);
        assertThat(event.get("pendingDraft").get("capacity").asInt()).isEqualTo(4);
    }

    @Test
    void publishingARevisionThatGrowsTheGridApplies() throws Exception {
        UUID eventId = createPublishedEvent(organizerToken, ROW_A, 4);
        assertThat(book(eventId, List.of("A1", "A4"), customerToken, "key-1").getResponse().getStatus())
                .isEqualTo(201);
        Instant startsAt = inDays(9);
        assertThat(putJson("/api/events/" + eventId,
                Map.of("title", "Bigger", "venue", "Hall", "startsAt", startsAt.toString(), "endsAt",
                        startsAt.plusSeconds(3600).toString(), "seatMap",
                        Map.of("rows", List.of("A", "B"), "seatsPerRow", 5)),
                organizerToken).getResponse().getStatus()).isEqualTo(200);

        MvcResult publish = postWithoutBody("/api/events/" + eventId + "/publish", organizerToken);

        assertThat(publish.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(publish).get("capacity").asInt()).isEqualTo(10);
        assertThat(body(publish).get("seatsAvailable").asInt()).isEqualTo(8);
        assertThat(body(publish).get("seatMap").get("rows").toString()).isEqualTo("[\"A\",\"B\"]");
        assertThat(book(eventId, List.of("B5"), otherCustomerToken, "key-2").getResponse().getStatus())
                .isEqualTo(201);
    }

    private MvcResult book(UUID eventId, List<String> seatNumbers, String token, String idempotencyKey)
            throws Exception {
        return postBooking("/api/events/" + eventId + "/reservations", Map.of("seatNumbers", seatNumbers), token,
                idempotencyKey);
    }

    private int seatsAvailable(UUID eventId) throws Exception {
        MvcResult result = getAs("/api/events/" + eventId, null);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return body(result).get("seatsAvailable").asInt();
    }

    private static String statusOf(JsonNode seatMap, String seatNo) {
        for (JsonNode seat : seatMap.get("seats")) {
            if (seatNo.equals(seat.get("seatNo").asString())) {
                return seat.get("status").asString();
            }
        }
        throw new AssertionError("Seat " + seatNo + " is missing from the seat map");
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
