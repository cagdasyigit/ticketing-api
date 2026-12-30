package com.example.ticketing.metrics;

/**
 * Tag values of the {@code ticketing.reservations} counter. Every value
 * describes
 * how a booking-related call ended, so the counter answers "how many holds did
 * we create, how many retries were answered from the idempotency record, and
 * why
 * were the rest refused".
 */
public enum ReservationOutcome {

    /** A new PENDING hold was created. */
    CREATED("created"),

    /** A duplicate Idempotency-Key replayed the recorded response. */
    REPLAYED("replayed"),

    /** The seat claim found fewer free seats than requested. */
    INSUFFICIENT_SEATS("insufficient_seats"),

    /**
     * A confirm or cancel was refused because the reservation was already final.
     */
    INVALID_STATE("invalid_state"),

    /** A confirm arrived after the hold had expired. */
    EXPIRED("expired");

    private final String tag;

    ReservationOutcome(String tag) {
        this.tag = tag;
    }

    public String tag() {
        return tag;
    }

}
