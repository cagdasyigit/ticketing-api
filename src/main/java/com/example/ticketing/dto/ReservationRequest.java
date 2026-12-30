package com.example.ticketing.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;

/**
 * @param seats number of seats to hold; a sane lower bound is Bean Validation,
 *              the
 *              business upper bound
 *              (`app.reservations.max-seats-per-reservation`) is enforced by
 *              the
 *              service because it comes from configuration.
 */
@Schema(description = "A request to hold seats on a published event")
public record ReservationRequest(
        @Schema(description = "How many seats to hold; 1 up to the configured per-reservation limit (default 5)", example = "2") @Min(1) int seats) {
}
