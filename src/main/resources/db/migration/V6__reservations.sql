CREATE TABLE reservations (
    id         UUID PRIMARY KEY,
    event_id   UUID NOT NULL,
    user_id    UUID NOT NULL,
    status     VARCHAR(16) NOT NULL,
    seats      INTEGER NOT NULL,
    created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_reservations_event FOREIGN KEY (event_id) REFERENCES events (id),
    CONSTRAINT fk_reservations_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_reservations_seats CHECK (seats > 0)
);

CREATE INDEX idx_reservations_event_status ON reservations (event_id, status);
CREATE INDEX idx_reservations_user ON reservations (user_id);
-- Backs the expiry sweep: PENDING rows whose expires_at has passed.
CREATE INDEX idx_reservations_pending_expiry ON reservations (status, expires_at);
