ALTER TABLE events ADD COLUMN reserved_seats INTEGER NOT NULL DEFAULT 0;

-- The invariant behind "no oversell": seats held by PENDING/CONFIRMED reservations can
-- never exceed capacity, and the counter can never go negative. Application code checks
-- this first; the constraint is the backstop.
ALTER TABLE events ADD CONSTRAINT ck_events_reserved_seats
    CHECK (reserved_seats >= 0 AND reserved_seats <= capacity);
