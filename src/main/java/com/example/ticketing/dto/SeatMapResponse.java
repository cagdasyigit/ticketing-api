package com.example.ticketing.dto;

import java.util.List;

/**
 * Body of {@code GET /api/events/{id}/seats}: the event's grid with the current
 * status of its seats ({@code AVAILABLE}, {@code HELD}, {@code CONFIRMED}).
 *
 * @param seats every seat of the grid in row-major order; with {@code ?row=A}
 *              only that row (the totals still describe the whole event)
 */
public record SeatMapResponse(List<String> rows, int seatsPerRow, int capacity, int seatsAvailable,
        List<SeatView> seats) {
}
