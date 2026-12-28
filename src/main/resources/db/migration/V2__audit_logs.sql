CREATE TABLE audit_logs (
    id            UUID PRIMARY KEY,
    actor_id      UUID,
    action        VARCHAR(64) NOT NULL,
    resource_type VARCHAR(64) NOT NULL,
    resource_id   VARCHAR(320),
    ip            VARCHAR(45),
    user_agent    VARCHAR(512),
    created_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_audit_logs_actor ON audit_logs (actor_id, created_at);
CREATE INDEX idx_audit_logs_action ON audit_logs (action, created_at);
