CREATE TABLE events (
    id           UUID PRIMARY KEY,
    owner_id     UUID NOT NULL,
    title        VARCHAR(200) NOT NULL,
    venue        VARCHAR(200) NOT NULL,
    starts_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    ends_at      TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    capacity     INTEGER NOT NULL,
    published    BOOLEAN NOT NULL DEFAULT FALSE,
    version      BIGINT NOT NULL DEFAULT 0,
    created_at   TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    updated_at   TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    published_at TIMESTAMP(6) WITH TIME ZONE,
    CONSTRAINT fk_events_owner FOREIGN KEY (owner_id) REFERENCES users (id),
    CONSTRAINT ck_events_capacity CHECK (capacity > 0),
    CONSTRAINT ck_events_time_range CHECK (ends_at > starts_at)
);

-- Management list: filtered by owner, default sort updated_at desc.
CREATE INDEX idx_events_owner_updated ON events (owner_id, updated_at);
-- Public discovery: published only, window on starts_at.
CREATE INDEX idx_events_public ON events (published, starts_at);
