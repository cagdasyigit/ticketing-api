package com.example.ticketing.domain;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One seat of one reservation ({@code event_id} is repeated here on purpose:
 * the
 * unique constraint {@code (event_id, seat_no)} is what makes a second booking
 * of
 * the same seat impossible, and it needs the event in the same row).
 *
 * The row exists for as long as the reservation holds the seat: cancelling or
 * letting the hold expire deletes it, which frees the seat for the next
 * booking.
 */
@Entity
@Table(name = "reservation_seats")
public class ReservationSeat {

    @Id
    private UUID id;

    @Column(name = "reservation_id", nullable = false)
    private UUID reservationId;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "seat_no", nullable = false, length = 16)
    private String seatNo;

    protected ReservationSeat() {
    }

    private ReservationSeat(UUID reservationId, UUID eventId, String seatNo) {
        this.id = UUID.randomUUID();
        this.reservationId = reservationId;
        this.eventId = eventId;
        this.seatNo = seatNo;
    }

    public static ReservationSeat of(UUID reservationId, UUID eventId, String seatNo) {
        return new ReservationSeat(reservationId, eventId, seatNo);
    }

    public UUID getId() {
        return id;
    }

    public UUID getReservationId() {
        return reservationId;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getSeatNo() {
        return seatNo;
    }

}
