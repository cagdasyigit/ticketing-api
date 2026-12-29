package com.example.ticketing.domain;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.enums.AuditAction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Security-relevant event trail. Deliberately has no foreign key to
 * {@code users} so that
 * entries survive user deletion and cannot be rewritten through the user
 * aggregate.
 */
@Entity
@Table(name = "audit_logs")
public class AuditLog {

	@Id
	private UUID id;

	@Column(name = "actor_id")
	private @Nullable UUID actorId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 64)
	private AuditAction action;

	@Column(name = "resource_type", nullable = false, length = 64)
	private String resourceType;

	@Column(name = "resource_id", length = 320)
	private @Nullable String resourceId;

	@Column(length = 45)
	private @Nullable String ip;

	@Column(name = "user_agent", length = 512)
	private @Nullable String userAgent;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	protected AuditLog() {
	}

	private AuditLog(@Nullable UUID actorId, AuditAction action, String resourceType, @Nullable String resourceId,
			@Nullable String ip, @Nullable String userAgent, Instant createdAt) {
		this.id = UUID.randomUUID();
		this.actorId = actorId;
		this.action = action;
		this.resourceType = resourceType;
		this.resourceId = resourceId;
		this.ip = ip;
		this.userAgent = userAgent;
		this.createdAt = createdAt;
	}

	public static AuditLog of(@Nullable UUID actorId, AuditAction action, String resourceType,
			@Nullable String resourceId, @Nullable String ip, @Nullable String userAgent, Instant createdAt) {
		return new AuditLog(actorId, action, resourceType, resourceId, ip, userAgent, createdAt);
	}

	public UUID getId() {
		return id;
	}

	public @Nullable UUID getActorId() {
		return actorId;
	}

	public AuditAction getAction() {
		return action;
	}

	public String getResourceType() {
		return resourceType;
	}

	public @Nullable String getResourceId() {
		return resourceId;
	}

	public @Nullable String getIp() {
		return ip;
	}

	public @Nullable String getUserAgent() {
		return userAgent;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}
