-- Numbered-seat reservations.
--
-- An event now carries a rectangular seat grid (row labels + seats per row) and a
-- reservation owns individual seat numbers through `reservation_seats`. The
-- `events.reserved_seats` counter is replaced by the count of those rows, so the
-- no-oversell guarantee moves from a conditional UPDATE to the unique constraint
-- on (event_id, seat_no).

ALTER TABLE events ADD COLUMN seat_rows VARCHAR(200);
ALTER TABLE events ADD COLUMN seats_per_row INTEGER;

-- Existing events keep their capacity: a single row 'A' with `capacity` seats.
UPDATE events SET seat_rows = 'A', seats_per_row = capacity;

ALTER TABLE events ALTER COLUMN seat_rows SET NOT NULL;
ALTER TABLE events ALTER COLUMN seats_per_row SET NOT NULL;

ALTER TABLE events ADD CONSTRAINT ck_events_seat_grid
    CHECK (seats_per_row >= 1 AND capacity >= 1);

-- A pending draft carries the grid it would switch the event to on publish.
ALTER TABLE event_drafts ADD COLUMN seat_rows VARCHAR(200);
ALTER TABLE event_drafts ADD COLUMN seats_per_row INTEGER;

UPDATE event_drafts SET seat_rows = 'A', seats_per_row = capacity;

ALTER TABLE event_drafts ALTER COLUMN seat_rows SET NOT NULL;
ALTER TABLE event_drafts ALTER COLUMN seats_per_row SET NOT NULL;

ALTER TABLE event_drafts ADD CONSTRAINT ck_event_drafts_seat_grid
    CHECK (seats_per_row >= 1 AND capacity >= 1);

ALTER TABLE events DROP CONSTRAINT ck_events_reserved_seats;
ALTER TABLE events DROP COLUMN reserved_seats;

CREATE TABLE reservation_seats (
    id             UUID PRIMARY KEY,
    reservation_id UUID NOT NULL,
    event_id       UUID NOT NULL,
    seat_no        VARCHAR(16) NOT NULL,
    CONSTRAINT fk_reservation_seats_reservation FOREIGN KEY (reservation_id)
        REFERENCES reservations (id) ON DELETE CASCADE,
    CONSTRAINT fk_reservation_seats_event FOREIGN KEY (event_id) REFERENCES events (id),
    -- The no-oversell guarantee: one row per (event, seat), for as long as the
    -- reservation holds it. Releasing a seat deletes its row.
    CONSTRAINT uq_reservation_seats_event_seat UNIQUE (event_id, seat_no)
);

-- Backfill: every PENDING/CONFIRMED reservation keeps `seats` consecutive seats of
-- its event's single-row grid ('A'), in creation order.
INSERT INTO reservation_seats (id, reservation_id, event_id, seat_no)
WITH RECURSIVE seated (reservation_id, event_id, seats_before, seats) AS (
    SELECT r.id AS reservation_id,
           r.event_id,
           COALESCE(SUM(r.seats) OVER (PARTITION BY r.event_id ORDER BY r.created_at, r.id
                                       ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS seats_before,
           r.seats
    FROM reservations r
    WHERE r.status IN ('PENDING', 'CONFIRMED')
),
seat_numbers (reservation_id, event_id, seat_no, remaining) AS (
    SELECT reservation_id, event_id, seats_before + 1, seats
    FROM seated
    UNION ALL
    SELECT reservation_id, event_id, seat_no + 1, remaining - 1
    FROM seat_numbers
    WHERE remaining > 1
)
SELECT RANDOM_UUID(), reservation_id, event_id, 'A' || CAST(seat_no AS VARCHAR)
FROM seat_numbers;
