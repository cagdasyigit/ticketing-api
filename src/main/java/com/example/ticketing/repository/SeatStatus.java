package com.example.ticketing.repository;

import com.example.ticketing.enums.ReservationStatus;

/**
 * A held seat together with the status of the reservation that holds it; the
 * building block of the seat map.
 */
public record SeatStatus(String seatNo, ReservationStatus status) {
}
