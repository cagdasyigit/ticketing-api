package com.example.ticketing.reservation;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.domain.User;
import com.example.ticketing.enums.Role;
import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Authorization matrix for the reservation endpoints: the holder creates and
 * reads, the
 * event's organizer (or an admin) confirms, and holder, organizer or admin may
 * cancel.
 */
class ReservationSecurityIT extends AbstractApiIT {

    private User customer;

    private String organizerToken;

    private String otherOrganizerToken;

    private String adminToken;

    private String customerToken;

    private String otherCustomerToken;

    private UUID eventId;

    private String reservationId;

    @BeforeEach
    void setUp() throws Exception {
        saveUser("organizer@example.com", Role.ORGANIZER);
        saveUser("organizer2@example.com", Role.ORGANIZER);
        saveUser("admin@example.com", Role.ADMIN);
        customer = saveUser("customer@example.com", Role.CUSTOMER);
        saveUser("customer2@example.com", Role.CUSTOMER);

        organizerToken = accessToken("organizer@example.com");
        otherOrganizerToken = accessToken("organizer2@example.com");
        adminToken = accessToken("admin@example.com");
        customerToken = accessToken("customer@example.com");
        otherCustomerToken = accessToken("customer2@example.com");

        eventId = createPublishedEvent(organizerToken, List.of("A"), 10);
        MvcResult booked = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A1", "A2")), customerToken,
                "key-1");
        assertThat(booked.getResponse().getStatus()).isEqualTo(201);
        reservationId = body(booked).get("id").asString();
    }

    @Test
    void bookingRequiresAuthentication() throws Exception {
        MvcResult anonymous = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A1")), null, "key-anon");

        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
        assertThat(anonymous.getResponse().getHeader("WWW-Authenticate")).startsWith("Bearer");
    }

    @Test
    void anyAuthenticatedUserMayBookIncludingTheOrganizer() throws Exception {
        MvcResult asOrganizer = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A3")), organizerToken,
                "key-org");
        MvcResult asOtherCustomer = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A4")),
                otherCustomerToken, "key-other");

        assertThat(asOrganizer.getResponse().getStatus()).isEqualTo(201);
        assertThat(asOtherCustomer.getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void theHolderConfirmsTheirOwnReservation() throws Exception {
        MvcResult confirm = postWithoutBody(confirmPath(), customerToken);

        assertThat(confirm.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(confirm).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(seatsAvailable()).isEqualTo(8);
    }

    @Test
    void theEventOrganizerCannotConfirmAReservation() throws Exception {
        MvcResult confirm = postWithoutBody(confirmPath(), organizerToken);

        assertThat(confirm.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(confirm).get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(reservationRepository.findById(UUID.fromString(reservationId)).orElseThrow().getStatus()
                .toString()).isEqualTo("PENDING");
    }

    @Test
    void anUnrelatedOrganizerCannotConfirmOrCancel() throws Exception {
        MvcResult confirm = postWithoutBody(confirmPath(), otherOrganizerToken);
        MvcResult cancel = postWithoutBody(cancelPath(), otherOrganizerToken);

        assertThat(confirm.getResponse().getStatus()).isEqualTo(403);
        assertThat(cancel.getResponse().getStatus()).isEqualTo(403);
        assertThat(seatsAvailable()).isEqualTo(8);
    }

    @Test
    void anUnrelatedCustomerCannotSeeOrCancelTheReservation() throws Exception {
        MvcResult read = getAs("/api/reservations/" + reservationId, otherCustomerToken);
        MvcResult cancel = postWithoutBody(cancelPath(), otherCustomerToken);

        assertThat(read.getResponse().getStatus()).isEqualTo(403);
        assertThat(cancel.getResponse().getStatus()).isEqualTo(403);
        assertThat(seatsAvailable()).isEqualTo(8);
    }

    @Test
    void theOrganizerCanCancelWhatOnlyTheHolderOrAnAdminCanConfirm() throws Exception {
        MvcResult cancel = postWithoutBody(cancelPath(), organizerToken);
        assertThat(cancel.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(cancel).get("status").asString()).isEqualTo("CANCELLED");

        // A fresh hold is confirmed by its holder…
        MvcResult second = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A1")), otherCustomerToken,
                "key-2");
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        String secondId = body(second).get("id").asString();
        assertThat(postWithoutBody("/api/reservations/" + secondId + "/confirm", otherCustomerToken).getResponse()
                .getStatus()).isEqualTo(200);

        // …but the event's organizer cannot confirm it, only cancel it.
        MvcResult third = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A2")), customerToken, "key-3");
        String thirdId = body(third).get("id").asString();
        assertThat(postWithoutBody("/api/reservations/" + thirdId + "/confirm", organizerToken).getResponse()
                .getStatus()).isEqualTo(403);
        assertThat(postWithoutBody("/api/reservations/" + thirdId + "/cancel", organizerToken).getResponse()
                .getStatus()).isEqualTo(200);
    }

    @Test
    void anAdminCanCancelAndConfirmAnyReservation() throws Exception {
        assertThat(postWithoutBody(cancelPath(), adminToken).getResponse().getStatus()).isEqualTo(200);
        assertThat(seatsAvailable()).isEqualTo(10);

        MvcResult booked = postBooking(bookingPath(), Map.of("seatNumbers", List.of("A1")), customerToken,
                "key-admin");
        String id = body(booked).get("id").asString();
        MvcResult confirmed = postWithoutBody("/api/reservations/" + id + "/confirm", adminToken);

        assertThat(confirmed.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(confirmed).get("status").asString()).isEqualTo("CONFIRMED");
    }

    @Test
    void listingAnEventsReservationsIsRestrictedToItsOrganizerAndAdmins() throws Exception {
        MvcResult asOrganizer = getAs("/api/events/" + eventId + "/reservations", organizerToken);
        MvcResult asAdmin = getAs("/api/events/" + eventId + "/reservations", adminToken);
        MvcResult asCustomer = getAs("/api/events/" + eventId + "/reservations", customerToken);
        MvcResult asOtherOrganizer = getAs("/api/events/" + eventId + "/reservations", otherOrganizerToken);

        assertThat(asOrganizer.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(asOrganizer).get("totalElements").asLong()).isEqualTo(1);
        assertThat(asAdmin.getResponse().getStatus()).isEqualTo(200);
        assertThat(asCustomer.getResponse().getStatus()).isEqualTo(403);
        assertThat(asOtherOrganizer.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void anonymousCallersCannotListOrReadReservations() throws Exception {
        assertThat(getAs("/api/events/" + eventId + "/reservations", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs("/api/reservations/" + reservationId, null).getResponse().getStatus()).isEqualTo(401);
        assertThat(postWithoutBody(confirmPath(), null).getResponse().getStatus()).isEqualTo(401);
        assertThat(postWithoutBody(cancelPath(), null).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void aCustomerCannotListTheReservationsOfAnEventTheyBooked() throws Exception {
        MvcResult list = getAs("/api/events/" + eventId + "/reservations", customerToken);

        assertThat(list.getResponse().getStatus()).isEqualTo(403);
        // …but they can read the one they hold.
        MvcResult own = getAs("/api/reservations/" + reservationId, customerToken);
        assertThat(own.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(own);
        assertThat(body.get("userId").asString()).isEqualTo(customer.getId().toString());
    }

    @Test
    void anOrganizerCannotReadAReservationTheyDoNotHold() throws Exception {
        MvcResult read = getAs("/api/reservations/" + reservationId, organizerToken);

        assertThat(read.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void aMissingReservationIsNotFound() throws Exception {
        MvcResult missing = getAs("/api/reservations/" + UUID.randomUUID(), customerToken);

        assertThat(missing.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(missing).get("code").asString()).isEqualTo("RESERVATION_NOT_FOUND");
    }

    private String bookingPath() {
        return "/api/events/" + eventId + "/reservations";
    }

    private String confirmPath() {
        return "/api/reservations/" + reservationId + "/confirm";
    }

    private String cancelPath() {
        return "/api/reservations/" + reservationId + "/cancel";
    }

    private int seatsAvailable() throws Exception {
        return body(getAs("/api/events/" + eventId, null)).get("seatsAvailable").asInt();
    }

}
