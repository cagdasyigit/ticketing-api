package com.example.ticketing.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * Opaque refresh token. Only the SHA-256 hash of the raw token is persisted;
 * the raw
 * value exists exclusively in the response returned to the client.
 *
 * Tokens issued from the same login share a {@code familyId}. Rotating a token
 * revokes the
 * old row and links it to its successor; presenting a revoked token proves the
 * token
 * leaked, so the entire family is revoked.
 */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

	@Id
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private User user;

	@Column(name = "token_hash", nullable = false, unique = true, length = 64)
	private String tokenHash;

	@Column(name = "family_id", nullable = false)
	private UUID familyId;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Column(name = "replaced_by_hash", length = 64)
	private String replacedByHash;

	protected RefreshToken() {
	}

	private RefreshToken(UUID id, User user, String tokenHash, UUID familyId, Instant createdAt, Instant expiresAt) {
		this.id = id;
		this.user = user;
		this.tokenHash = tokenHash;
		this.familyId = familyId;
		this.createdAt = createdAt;
		this.expiresAt = expiresAt;
	}

	public static RefreshToken issue(User user, String tokenHash, UUID familyId, Instant now, Instant expiresAt) {
		return new RefreshToken(UUID.randomUUID(), user, tokenHash, familyId, now, expiresAt);
	}

	public boolean isRevoked() {
		return revokedAt != null;
	}

	public boolean isExpired(Instant now) {
		return !expiresAt.isAfter(now);
	}

	public UUID getId() {
		return id;
	}

	/** Returns the owning user id without initialising the lazy association. */
	public UUID getUserId() {
		return user.getId();
	}

	public String getTokenHash() {
		return tokenHash;
	}

	public UUID getFamilyId() {
		return familyId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public Instant getRevokedAt() {
		return revokedAt;
	}

	public String getReplacedByHash() {
		return replacedByHash;
	}

}
