package com.example.ticketing.seats;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Seat label helpers. A seat label is the row label followed by the seat number
 * ({@code A7}): row labels are 1-4 letters and the number is 1-based, so a
 * label
 * always parses unambiguously.
 */
public final class SeatLabels {

    /** Row labels are short so that {@code <ROW><number>} stays readable. */
    public static final int MAX_ROW_LABEL_LENGTH = 4;

    public static final int MAX_SEATS_PER_ROW = 1_000;

    private static final Pattern ROW_LABEL = Pattern.compile("[A-Z]{1," + MAX_ROW_LABEL_LENGTH + "}");

    private static final Pattern SEAT_LABEL = Pattern
            .compile("([A-Z]{1," + MAX_ROW_LABEL_LENGTH + "})([1-9][0-9]{0,3})");

    private SeatLabels() {
    }

    /** Orders labels by row, then by seat number, so A2 comes before A10. */
    public static final Comparator<String> SEAT_ORDER = Comparator
            .comparing((String label) -> parse(label).map(SeatId::row).orElse(label))
            .thenComparingInt(label -> parse(label).map(SeatId::number).orElse(0));

    /**
     * Canonical form of user input: trimmed and upper cased. Comparisions always
     * use the canonical form, so {@code " a7 "} and {@code "A7"} are the same seat.
     */
    public static String normalise(String value) {
        return (value == null) ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    /** Row labels are normalised like seat labels. */
    public static List<String> normaliseRows(List<String> rows) {
        return (rows == null) ? List.of() : rows.stream().map(SeatLabels::normalise).toList();
    }

    public static boolean isRowLabel(String label) {
        return label != null && ROW_LABEL.matcher(label).matches();
    }

    public static String seatLabel(String row, int number) {
        return row + number;
    }

    /**
     * Parses {@code A12} into (A, 12); empty when the label is not a seat label at
     * all (unknown row labels are rejected by {@link SeatMap#contains(String)}).
     */
    public static Optional<SeatId> parse(String seatNo) {
        if (seatNo == null) {
            return Optional.empty();
        }
        Matcher matcher = SEAT_LABEL.matcher(seatNo);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return Optional.of(new SeatId(matcher.group(1), Integer.parseInt(matcher.group(2))));
    }

    /** Parsed position of a seat label. */
    public record SeatId(String row, int number) {
    }

}
