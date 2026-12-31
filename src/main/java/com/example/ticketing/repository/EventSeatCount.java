package com.example.ticketing.repository;

import java.util.UUID;

/**
 * Number of seats currently held by an event's reservations, used to batch the
 * {@code seatsAvailable} calculation of a page of events.
 */
public record EventSeatCount(UUID eventId, long seats) {
}
