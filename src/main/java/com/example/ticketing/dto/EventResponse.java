package com.example.ticketing.dto;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.domain.Event;

/**
 * Uniform representation of an event (live content only) — the same body for
 * every caller; authorization decides whether the caller gets a 200 or a 404.
 * Pending revisions are never part of this view.
 *
 * @param seatsAvailable seats nobody holds: capacity minus the seats in
 *                       {@code reservation_seats}
 */
public record EventResponse(UUID id, UUID ownerId, String title, String venue, Instant startsAt, Instant endsAt,
        int capacity, int seatsAvailable, SeatMapView seatMap, boolean published, long version, Instant createdAt,
        Instant updatedAt, @Nullable Instant publishedAt) {

    public static EventResponse from(Event event, long seatsTaken) {
        return new EventResponse(event.getId(), event.getOwnerId(), event.getTitle(), event.getVenue(),
                event.getStartsAt(), event.getEndsAt(), event.getCapacity(),
                (int) (event.getCapacity() - seatsTaken), SeatMapView.from(event), event.isPublished(),
                event.getVersion(), event.getCreatedAt(), event.getUpdatedAt(), event.getPublishedAt());
    }

}
