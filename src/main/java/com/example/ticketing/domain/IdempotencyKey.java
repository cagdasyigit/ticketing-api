package com.example.ticketing.domain;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.enums.IdempotencyStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One recorded attempt at an idempotent operation, scoped by (user, endpoint,
 * key).
 *
 * A row is written IN_PROGRESS and completed inside the same transaction as the
 * operation
 * itself, so other requests never observe IN_PROGRESS; the unique constraint on
 * the scope
 * is what serialises concurrent duplicates. `requestHash` detects a key reused
 * with a
 * different payload, and the stored status/body let a repeat return the
 * original response.
 * `ttl` is the instant after which the key may be reused.
 */
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    private UUID id;

    @Column(name = "idempotency_key", nullable = false, length = 255)
    private String key;

    @Column(nullable = false, length = 255)
    private String endpoint;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "response_hash", length = 64)
    private @Nullable String responseHash;

    @Column(name = "response_status")
    private @Nullable Integer responseStatus;

    @Column(name = "response_body", length = 4000)
    private @Nullable String responseBody;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private IdempotencyStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Expiry instant: after this moment the key may be reused. */
    @Column(nullable = false)
    private Instant ttl;

    protected IdempotencyKey() {
    }

    private IdempotencyKey(String key, String endpoint, UUID userId, String requestHash, Instant now, Instant ttl) {
        this.id = UUID.randomUUID();
        this.key = key;
        this.endpoint = endpoint;
        this.userId = userId;
        this.requestHash = requestHash;
        this.status = IdempotencyStatus.IN_PROGRESS;
        this.createdAt = now;
        this.ttl = ttl;
    }

    public static IdempotencyKey inProgress(String key, String endpoint, UUID userId, String requestHash, Instant now,
            Instant ttl) {
        return new IdempotencyKey(key, endpoint, userId, requestHash, now, ttl);
    }

    public void complete(int responseStatus, String responseBody, String responseHash) {
        this.status = IdempotencyStatus.COMPLETED;
        this.responseStatus = responseStatus;
        this.responseBody = responseBody;
        this.responseHash = responseHash;
    }

    public UUID getId() {
        return id;
    }

    public String getKey() {
        return key;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public @Nullable String getResponseHash() {
        return responseHash;
    }

    public @Nullable Integer getResponseStatus() {
        return responseStatus;
    }

    public @Nullable String getResponseBody() {
        return responseBody;
    }

    public IdempotencyStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getTtl() {
        return ttl;
    }

}
