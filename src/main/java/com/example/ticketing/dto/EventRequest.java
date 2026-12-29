package com.example.ticketing.dto;

import java.time.Instant;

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
public record EventRequest(@NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 200) String venue,
        @NotNull Instant startsAt, @NotNull Instant endsAt, @Min(1) @Max(100000) int capacity) {
}
