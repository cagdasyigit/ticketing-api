package com.example.ticketing.domain;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.seats.SeatMap;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Live representation of an event — what the public sees once it is published.
 *
 * Unpublished events are edited in place. Once published, edits go to a single
 * {@link EventDraft} and only reach this row when the owner publishes again, so
 * the public
 * representation never changes silently.
 *
 * {@code version} is the optimistic lock: concurrent writers are rejected with
 * a 409 instead
 * of silently overwriting each other.
 */
@Entity
@Table(name = "events")
public class Event {

    @Id
    private UUID id;

    @Column(name = "owner_id", nullable = false)
    private UUID ownerId;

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

    @Column(nullable = false)
    private boolean published;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "published_at")
    private @Nullable Instant publishedAt;

    /**
     * Seats held by PENDING and CONFIRMED reservations live in
     * {@code reservation_seats}, one row per (event, seat). This entity only owns
     * the
     * grid those seats come from; {@code capacity} is stored as rows x seatsPerRow
     * so
     * list sorting and responses do not have to recompute it.
     */

    protected Event() {
    }

    private Event(UUID ownerId, String title, String venue, Instant startsAt, Instant endsAt, SeatMap seatMap,
            Instant now) {
        this.id = UUID.randomUUID();
        this.ownerId = ownerId;
        this.title = title;
        this.venue = venue;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        setSeatMap(seatMap);
        this.published = false;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static Event draft(UUID ownerId, String title, String venue, Instant startsAt, Instant endsAt,
            SeatMap seatMap, Instant now) {
        return new Event(ownerId, title, venue, startsAt, endsAt, seatMap, now);
    }

    /** In-place edit, only legal while the event has never been published. */
    public void updateContent(String title, String venue, Instant startsAt, Instant endsAt, SeatMap seatMap,
            Instant now) {
        if (published) {
            throw new IllegalStateException("A published event is edited through its draft");
        }
        this.title = title;
        this.venue = venue;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        setSeatMap(seatMap);
        this.updatedAt = now;
    }

    /** First publication of an event. */
    public void publish(Instant now) {
        if (published) {
            throw new ConflictException(ErrorCode.EVENT_ALREADY_PUBLISHED, "Event is already published");
        }
        requireStartsInFuture(now, startsAt);
        this.published = true;
        this.publishedAt = now;
        this.updatedAt = now;
    }

    /** Applies a pending revision: the public content switches over atomically. */
    public void applyDraft(EventDraft draft, Instant now) {
        requireStartsInFuture(now, draft.getStartsAt());
        this.title = draft.getTitle();
        this.venue = draft.getVenue();
        this.startsAt = draft.getStartsAt();
        this.endsAt = draft.getEndsAt();
        setSeatMap(draft.seatMap());
        this.published = true;
        this.publishedAt = now;
        this.updatedAt = now;
    }

    private void setSeatMap(SeatMap seatMap) {
        this.seatRows = seatMap.csv();
        this.seatsPerRow = seatMap.seatsPerRow();
        this.capacity = seatMap.capacity();
    }

    /** The grid this event sells seats from. */
    public SeatMap seatMap() {
        return SeatMap.fromCsv(seatRows, seatsPerRow);
    }

    private static void requireStartsInFuture(Instant now, Instant startsAt) {
        if (!startsAt.isAfter(now)) {
            throw new BadRequestException("Event cannot be published after its start time");
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getOwnerId() {
        return ownerId;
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

    public boolean isPublished() {
        return published;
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

    public @Nullable Instant getPublishedAt() {
        return publishedAt;
    }

}
