-- At most one pending revision per event. A row exists only while an edit of an already
-- published event has not been published yet; publishing applies it to `events` and deletes it.
CREATE TABLE event_drafts (
    id         UUID PRIMARY KEY,
    event_id   UUID NOT NULL,
    title      VARCHAR(200) NOT NULL,
    venue      VARCHAR(200) NOT NULL,
    starts_at  TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    ends_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    capacity   INTEGER NOT NULL,
    version    BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_event_drafts_event UNIQUE (event_id),
    CONSTRAINT fk_event_drafts_event FOREIGN KEY (event_id) REFERENCES events (id) ON DELETE CASCADE,
    CONSTRAINT ck_event_drafts_capacity CHECK (capacity > 0),
    CONSTRAINT ck_event_drafts_time_range CHECK (ends_at > starts_at)
);
