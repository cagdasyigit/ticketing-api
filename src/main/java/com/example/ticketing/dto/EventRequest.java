package com.example.ticketing.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body for both {@code POST /api/events} and {@code PUT /api/events/{id}} — PUT
 * is a full
 * replacement, so both use the same fields.
 */
@Schema(description = "Content of an event; PUT is a full replacement")
public record EventRequest(
                @Schema(description = "Event title", example = "Jazz Night") @NotBlank @Size(max = 200) String title,
                @Schema(description = "Where the event takes place", example = "Blue Hall") @NotBlank @Size(max = 200) String venue,
                @Schema(description = "ISO-8601 instant; must be in the future on create and on publish") @NotNull Instant startsAt,
                @Schema(description = "ISO-8601 instant, must be after startsAt") @NotNull Instant endsAt,
                @Schema(description = "Total seats; cannot be published below the seats already reserved", example = "100") @Min(1) @Max(100000) int capacity) {
}
