package com.example.ticketing.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

/**
 * @param seatNumbers seat labels to hold, e.g. {@code ["A1","A7"]}; the list
 *                    shape
 *                    is Bean Validation, the event's grid, duplicates and the
 *                    configured per-reservation limit are checked by the
 *                    service.
 */
@Schema(description = "Seat numbers to hold on a published event")
public record ReservationRequest(
                @Schema(description = "Seat numbers, e.g. A1 or G30; 1 up to the configured per-reservation limit (default 5)", example = "[\"A1\",\"A2\"]") @NotEmpty List<@NotBlank String> seatNumbers) {
}
