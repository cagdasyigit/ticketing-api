package com.example.ticketing.dto;

import jakarta.validation.constraints.Min;

/**
 * @param seats number of seats to hold; a sane lower bound is Bean Validation,
 *              the
 *              business upper bound
 *              (`app.reservations.max-seats-per-reservation`) is enforced by
 *              the
 *              service because it comes from configuration.
 */
public record ReservationRequest(@Min(1) int seats) {
}
