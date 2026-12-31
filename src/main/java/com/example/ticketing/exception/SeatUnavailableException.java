package com.example.ticketing.exception;

import java.util.List;

/**
 * 409 SEAT_UNAVAILABLE: one or more requested seats are already held. Carries
 * the
 * conflicting seat numbers so the problem detail can list them
 * ({@code unavailableSeats}).
 */
public class SeatUnavailableException extends ConflictException {

    private final List<String> unavailableSeats;

    public SeatUnavailableException(List<String> unavailableSeats) {
        super(ErrorCode.SEAT_UNAVAILABLE, describe(unavailableSeats));
        this.unavailableSeats = List.copyOf(unavailableSeats);
    }

    public List<String> unavailableSeats() {
        return unavailableSeats;
    }

    private static String describe(List<String> seats) {
        if (seats == null || seats.isEmpty()) {
            return "One or more of the requested seats were just taken by another booking";
        }
        return "Seat(s) already taken: " + String.join(", ", seats);
    }

}
