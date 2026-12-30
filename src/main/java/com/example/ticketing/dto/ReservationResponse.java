package com.example.ticketing.dto;

import java.time.Instant;
import java.util.UUID;

import com.example.ticketing.domain.Reservation;
import com.example.ticketing.enums.ReservationStatus;

public record ReservationResponse(UUID id, UUID eventId, UUID userId, ReservationStatus status, int seats,
        Instant createdAt, Instant expiresAt) {

    public static ReservationResponse from(Reservation reservation) {
        return new ReservationResponse(reservation.getId(), reservation.getEventId(), reservation.getUserId(),
                reservation.getStatus(), reservation.getSeats(), reservation.getCreatedAt(),
                reservation.getExpiresAt());
    }

}
