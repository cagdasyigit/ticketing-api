CREATE TABLE idempotency_keys (
    id              UUID PRIMARY KEY,
    idempotency_key VARCHAR(255) NOT NULL,
    endpoint        VARCHAR(255) NOT NULL,
    user_id         UUID NOT NULL,
    request_hash    VARCHAR(64) NOT NULL,
    response_hash   VARCHAR(64),
    response_status INTEGER,
    response_body   VARCHAR(4000),
    status          VARCHAR(16) NOT NULL,
    created_at      TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    ttl             TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_idempotency_keys_scope UNIQUE (user_id, endpoint, idempotency_key)
);

CREATE INDEX idx_idempotency_keys_ttl ON idempotency_keys (ttl);
