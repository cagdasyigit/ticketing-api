package com.example.ticketing.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.ticketing.domain.EventDraft;

public interface EventDraftRepository extends JpaRepository<EventDraft, UUID> {

    Optional<EventDraft> findByEventId(UUID eventId);

    /** Batch lookup for list pages, avoids one query per event. */
    List<EventDraft> findByEventIdIn(Collection<UUID> eventIds);

}
