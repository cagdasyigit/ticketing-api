package com.example.ticketing.dto;

import java.time.Instant;
import java.util.UUID;

import com.example.ticketing.domain.EventDraft;

/** The pending revision of an already published event. */
public record EventDraftResponse(UUID id, String title, String venue, Instant startsAt, Instant endsAt, int capacity,
        Instant createdAt, Instant updatedAt) {

    public static EventDraftResponse from(EventDraft draft) {
        return new EventDraftResponse(draft.getId(), draft.getTitle(), draft.getVenue(), draft.getStartsAt(),
                draft.getEndsAt(), draft.getCapacity(), draft.getCreatedAt(), draft.getUpdatedAt());
    }

}
