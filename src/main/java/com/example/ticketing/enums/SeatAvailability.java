package com.example.ticketing.enums;

/**
 * What a seat of an event is currently doing, as shown by the seat map.
 */
public enum SeatAvailability {

    /** Nobody holds the seat; it can be booked. */
    AVAILABLE,

    /** Held by a PENDING reservation until its hold expires. */
    HELD,

    /** Held by a CONFIRMED reservation. */
    CONFIRMED

}
