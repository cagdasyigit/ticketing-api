package com.example.ticketing.domain;

import java.time.Instant;
import java.util.UUID;

import com.example.ticketing.seats.SeatMap;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Pending revision of an already published event. At most one per event (unique
 * {@code event_id}); repeated edits update this row in place, and publishing
 * copies it into
 * {@link Event} and deletes it. Holding {@code eventId} as a plain UUID keeps
 * the draft
 * independent of the event's persistence context.
 */
@Entity
@Table(name = "event_drafts")
public class EventDraft {

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 200)
    private String venue;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @Column(nullable = false)
    private int capacity;

    /** Canonical comma separated seat row labels, e.g. {@code A,B,C}. */
    @Column(name = "seat_rows", nullable = false, length = 200)
    private String seatRows;

    @Column(name = "seats_per_row", nullable = false)
    private int seatsPerRow;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected EventDraft() {
    }

    private EventDraft(UUID eventId, String title, String venue, Instant startsAt, Instant endsAt, SeatMap seatMap,
            Instant now) {
        this.id = UUID.randomUUID();
        this.eventId = eventId;
        this.title = title;
        this.venue = venue;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        setSeatMap(seatMap);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static EventDraft of(UUID eventId, String title, String venue, Instant startsAt, Instant endsAt,
            SeatMap seatMap, Instant now) {
        return new EventDraft(eventId, title, venue, startsAt, endsAt, seatMap, now);
    }

    public void updateContent(String title, String venue, Instant startsAt, Instant endsAt, SeatMap seatMap,
            Instant now) {
        this.title = title;
        this.venue = venue;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        setSeatMap(seatMap);
        this.updatedAt = now;
    }

    private void setSeatMap(SeatMap seatMap) {
        this.seatRows = seatMap.csv();
        this.seatsPerRow = seatMap.seatsPerRow();
        this.capacity = seatMap.capacity();
    }

    /** The grid this revision would switch the event to. */
    public SeatMap seatMap() {
        return SeatMap.fromCsv(seatRows, seatsPerRow);
    }

    public UUID getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getTitle() {
        return title;
    }

    public String getVenue() {
        return venue;
    }

    public Instant getStartsAt() {
        return startsAt;
    }

    public Instant getEndsAt() {
        return endsAt;
    }

    public int getCapacity() {
        return capacity;
    }

    public String getSeatRows() {
        return seatRows;
    }

    public int getSeatsPerRow() {
        return seatsPerRow;
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

}
