package com.example.ticketing.domain;

import java.time.Instant;
import java.util.UUID;

import com.example.ticketing.enums.ReservationStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A hold on seats for one event made by one user.
 *
 * Strict state machine: PENDING -> CONFIRMED (terminal) and PENDING ->
 * CANCELLED
 * (terminal). Both transitions are conditional UPDATEs keyed on status, so
 * concurrent
 * callers cannot both win and seats are released exactly once; that is why the
 * entity
 * carries no @Version column.
 *
 * `expiresAt` is the hold deadline, meaningful while the reservation is
 * PENDING. An
 * overdue PENDING row is cancelled by the expiry sweep (or by its owner
 * cancelling it
 * first), which releases the seats.
 */
@Entity
@Table(name = "reservations")
public class Reservation {

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReservationStatus status;

    @Column(nullable = false)
    private int seats;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected Reservation() {
    }

    private Reservation(UUID eventId, UUID userId, int seats, Instant now, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.eventId = eventId;
        this.userId = userId;
        this.status = ReservationStatus.PENDING;
        this.seats = seats;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public static Reservation hold(UUID eventId, UUID userId, int seats, Instant now, Instant expiresAt) {
        return new Reservation(eventId, userId, seats, now, expiresAt);
    }

    public UUID getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public UUID getUserId() {
        return userId;
    }

    public ReservationStatus getStatus() {
        return status;
    }

    public int getSeats() {
        return seats;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

}
