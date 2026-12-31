package com.example.ticketing.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

/**
 * Optional seat grid on an event request. Omitting it on
 * {@code POST /api/events}
 * uses the configured default (rows A-G, 30 seats per row); on
 * {@code PUT /api/events/{id}} it keeps the event's current grid.
 *
 * @param rows        row labels, unique, 1-4 letters each
 * @param seatsPerRow seats in every row, 1-1000
 */
@Schema(description = "Seat grid of the event: row labels plus the number of seats in each row")
public record SeatMapRequest(
        @Schema(description = "Row labels; each label is 1-4 letters and used once", example = "[\"A\",\"B\",\"C\"]") @NotEmpty List<@NotBlank String> rows,
        @Schema(description = "Seats per row, 1-1000", example = "30") int seatsPerRow) {
}
