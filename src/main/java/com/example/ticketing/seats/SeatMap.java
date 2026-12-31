package com.example.ticketing.seats;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Rectangular seat grid: the ordered row labels plus the number of seats in
 * every
 * row. With rows {@code A..G} and 30 seats per row the grid holds 210 seats
 * ({@code A1} .. {@code G30}).
 *
 * The grid is the authority on which seat numbers exist for an event; whether a
 * seat is still free is decided by the unique constraint on
 * {@code reservation_seats} (see ADR 0006).
 */
public record SeatMap(List<String> rows, int seatsPerRow) {

    /** Row labels are at most 4 letters and a row holds at most 1000 seats. */
    public static final int MAX_ROWS = 100;

    public SeatMap {
        rows = List.copyOf(rows);
        String problem = validate(rows, seatsPerRow);
        if (problem != null) {
            throw new IllegalArgumentException("Invalid seat map: " + problem);
        }
    }

    /**
     * Builds a grid from raw input: row labels are normalised (trimmed, upper
     * cased) before validation.
     *
     * @throws IllegalArgumentException when the grid is not a valid seat map
     */
    public static SeatMap from(List<String> rawRows, int seatsPerRow) {
        return new SeatMap(SeatLabels.normaliseRows(rawRows), seatsPerRow);
    }

    /** Rebuilds the grid from its stored canonical form ({@code A,B,C}). */
    public static SeatMap fromCsv(String rowsCsv, int seatsPerRow) {
        List<String> rows = (rowsCsv == null || rowsCsv.isBlank()) ? List.of() : List.of(rowsCsv.split(","));
        return new SeatMap(rows, seatsPerRow);
    }

    /**
     * Validates a grid; {@code null} means valid, otherwise the first problem
     * found.
     */
    public static String validate(List<String> rows, int seatsPerRow) {
        if (rows == null || rows.isEmpty()) {
            return "rows must not be empty";
        }
        if (rows.size() > MAX_ROWS) {
            return "at most %d rows are allowed".formatted(MAX_ROWS);
        }
        if (seatsPerRow < 1 || seatsPerRow > SeatLabels.MAX_SEATS_PER_ROW) {
            return "seatsPerRow must be between 1 and %d".formatted(SeatLabels.MAX_SEATS_PER_ROW);
        }
        Set<String> seen = new HashSet<>();
        for (String row : rows) {
            if (!SeatLabels.isRowLabel(row)) {
                return "row label '%s' must be 1-%d letters".formatted(row, SeatLabels.MAX_ROW_LABEL_LENGTH);
            }
            if (!seen.add(row)) {
                return "row label '%s' is used more than once".formatted(row);
            }
        }
        return null;
    }

    /** Stored canonical form of the row labels: {@code A,B,C}. */
    public String csv() {
        return String.join(",", rows);
    }

    public int capacity() {
        return rows.size() * seatsPerRow;
    }

    /** Every seat label of the grid, row-major ({@code A1..A30, B1..}). */
    public List<String> labels() {
        List<String> labels = new ArrayList<>(capacity());
        for (String row : rows) {
            for (int number = 1; number <= seatsPerRow; number++) {
                labels.add(SeatLabels.seatLabel(row, number));
            }
        }
        return labels;
    }

    /** Position of a label, when the row and the number exist in this grid. */
    public Optional<SeatLabels.SeatId> position(String seatNo) {
        return SeatLabels.parse(seatNo)
                .filter(seat -> rows.contains(seat.row()) && seat.number() <= seatsPerRow);
    }

    /**
     * True when {@code seatNo} is a seat of this grid (canonical form expected).
     */
    public boolean contains(String seatNo) {
        return position(seatNo).isPresent();
    }

}
