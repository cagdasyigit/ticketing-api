package com.example.ticketing.dto;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.EventDraft;

/**
 * Management view of an event: the live fields plus the pending revision, if
 * any. Used only on
 * owner/admin endpoints (create, update, publish, management list), so the
 * shape is the same
 * for every caller of those endpoints.
 */
public record ManagedEventResponse(UUID id, UUID ownerId, String title, String venue, Instant startsAt,
        Instant endsAt, int capacity, int seatsAvailable, SeatMapView seatMap, boolean published, long version,
        Instant createdAt, Instant updatedAt, @Nullable Instant publishedAt,
        @Nullable EventDraftResponse pendingDraft) {

    public static ManagedEventResponse of(Event event, @Nullable EventDraft pendingDraft, long seatsTaken) {
        return new ManagedEventResponse(event.getId(), event.getOwnerId(), event.getTitle(), event.getVenue(),
                event.getStartsAt(), event.getEndsAt(), event.getCapacity(),
                (int) (event.getCapacity() - seatsTaken), SeatMapView.from(event), event.isPublished(),
                event.getVersion(), event.getCreatedAt(), event.getUpdatedAt(), event.getPublishedAt(),
                pendingDraft == null ? null : EventDraftResponse.from(pendingDraft));
    }

}
