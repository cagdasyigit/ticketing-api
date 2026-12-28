package com.example.ticketing.audit;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.AuditAction;
import com.example.ticketing.domain.AuditLog;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.repository.AuditLogRepository;

/**
 * Writes the security audit trail.
 * <p>
 * Design points:
 * <ul>
 * <li>{@code REQUIRES_NEW}: the entry is committed independently, so it survives a rollback
 * of the business transaction and, more importantly, is written for failures (e.g. a failed
 * login) that have no successful business transaction at all.</li>
 * <li>Fail-open: an audit write failure is logged and swallowed. Losing an audit row is bad,
 * but refusing to let a user log in because the audit table is unavailable is worse for
 * availability; the failure is loud in the logs.</li>
 * <li>Never receives secrets — callers pass identifiers only.</li>
 * </ul>
 */
@Service
public class AuditService {

	private static final Logger log = LoggerFactory.getLogger(AuditService.class);

	private static final int MAX_RESOURCE_ID_LENGTH = 320;

	private static final int MAX_IP_LENGTH = 45;

	private static final int MAX_USER_AGENT_LENGTH = 512;

	private final AuditLogRepository auditLogRepository;

	private final Clock clock;

	public AuditService(AuditLogRepository auditLogRepository, Clock clock) {
		this.auditLogRepository = auditLogRepository;
		this.clock = clock;
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void record(@Nullable UUID actorId, AuditAction action, String resourceType, @Nullable String resourceId,
			ClientRequestContext context) {
		try {
			Instant now = clock.instant();
			AuditLog entry = AuditLog.of(actorId, action, resourceType, truncate(resourceId, MAX_RESOURCE_ID_LENGTH),
					truncate(context.ip(), MAX_IP_LENGTH), truncate(context.userAgent(), MAX_USER_AGENT_LENGTH), now);
			auditLogRepository.saveAndFlush(entry);
		}
		catch (RuntimeException ex) {
			log.warn("Audit write failed: action={} resourceType={}", action, resourceType, ex);
		}
	}

	private static @Nullable String truncate(@Nullable String value, int maxLength) {
		if (value == null || value.length() <= maxLength) {
			return value;
		}
		return value.substring(0, maxLength);
	}

}
