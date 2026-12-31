package com.example.ticketing.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.example.ticketing.domain.Reservation;
import com.example.ticketing.enums.ReservationStatus;
import com.example.ticketing.seats.SeatLabels;

public record ReservationResponse(UUID id, UUID eventId, UUID userId, ReservationStatus status, int seats,
        List<String> seatNumbers, Instant createdAt, Instant expiresAt) {

    public static ReservationResponse from(Reservation reservation, List<String> seatNumbers) {
        return new ReservationResponse(reservation.getId(), reservation.getEventId(), reservation.getUserId(),
                reservation.getStatus(), reservation.getSeats(),
                seatNumbers.stream().sorted(SeatLabels.SEAT_ORDER).toList(), reservation.getCreatedAt(),
                reservation.getExpiresAt());
    }

}
