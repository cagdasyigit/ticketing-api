package com.example.ticketing.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.JwtProperties;
import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.domain.RefreshToken;
import com.example.ticketing.domain.User;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.exception.InvalidRefreshTokenException;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.UserRepository;

/**
 * Issues and rotates opaque refresh tokens.
 *
 * A raw token is 256 random bits, so a plain SHA-256 is the right storage hash:
 * brute forcing
 * it is infeasible and, unlike BCrypt, it is deterministic - which is what
 * allows the atomic
 * {@code where token_hash = ? and revoked_at is null} rotation lookup.
 *
 * Note there is no {@code @Transactional} here on purpose. Rotation must not
 * happen inside one
 * transaction: when reuse is detected we revoke the whole token family and then
 * throw, and a
 * surrounding transaction would roll the revocation back. Each repository call
 * below is its
 * own transaction instead.
 */
@Service
public class RefreshTokenService {

	private static final int TOKEN_BYTES = 32;

	private static final String RESOURCE_TYPE = "REFRESH_TOKEN";

	private final SecureRandom secureRandom = new SecureRandom();

	private final RefreshTokenRepository refreshTokenRepository;

	private final UserRepository userRepository;

	private final AuditService auditService;

	private final JwtProperties jwtProperties;

	private final Clock clock;

	public RefreshTokenService(RefreshTokenRepository refreshTokenRepository, UserRepository userRepository,
			AuditService auditService, JwtProperties jwtProperties, Clock clock) {
		this.refreshTokenRepository = refreshTokenRepository;
		this.userRepository = userRepository;
		this.auditService = auditService;
		this.jwtProperties = jwtProperties;
		this.clock = clock;
	}

	/** Starts a new token family for a fresh login. */
	public IssuedRefreshToken issueForLogin(User user) {
		Instant now = clock.instant();
		String rawToken = generateRawToken();
		RefreshToken token = RefreshToken.issue(user, hash(rawToken), UUID.randomUUID(), now,
				now.plus(jwtProperties.getRefreshTtl()));
		refreshTokenRepository.save(token);
		return new IssuedRefreshToken(rawToken, token.getExpiresAt());
	}

	/**
	 * Exchanges a valid refresh token for a new one inside the same family. The
	 * presented token
	 * is revoked atomically; presenting an already-revoked token is treated as a
	 * leak and
	 * revokes every token of the family.
	 */
	public RotatedRefreshToken rotate(String rawRefreshToken, ClientRequestContext context) {
		Instant now = clock.instant();
		String tokenHash = hash(rawRefreshToken);

		RefreshToken current = refreshTokenRepository.findByTokenHash(tokenHash)
				.orElseThrow(InvalidRefreshTokenException::new);

		if (current.isRevoked()) {
			revokeFamilyAndAudit(current, now, context);
			throw new InvalidRefreshTokenException();
		}
		if (current.isExpired(now)) {
			throw new InvalidRefreshTokenException();
		}

		String newRawToken = generateRawToken();
		String newTokenHash = hash(newRawToken);

		// Only one concurrent request can flip the row from active to revoked; the
		// loser
		// observes 0 updated rows and is treated as reuse.
		int revoked = refreshTokenRepository.revokeIfActive(tokenHash, now, newTokenHash);
		if (revoked != 1) {
			revokeFamilyAndAudit(current, now, context);
			throw new InvalidRefreshTokenException();
		}

		User user = userRepository.getReferenceById(current.getUserId());
		RefreshToken next = RefreshToken.issue(user, newTokenHash, current.getFamilyId(), now,
				now.plus(jwtProperties.getRefreshTtl()));
		refreshTokenRepository.save(next);

		return new RotatedRefreshToken(current.getUserId(), next.getId(), newRawToken, next.getExpiresAt());
	}

	private void revokeFamilyAndAudit(RefreshToken token, Instant now, ClientRequestContext context) {
		refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
		auditService.record(token.getUserId(), AuditAction.REFRESH_TOKEN_REUSE_DETECTED, RESOURCE_TYPE,
				token.getId().toString(), context);
	}

	private String generateRawToken() {
		byte[] bytes = new byte[TOKEN_BYTES];
		secureRandom.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	static String hash(String rawToken) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(rawToken.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is required by the JLS", ex);
		}
	}

	public record IssuedRefreshToken(String rawToken, Instant expiresAt) {
	}

	public record RotatedRefreshToken(UUID userId, UUID tokenId, String rawToken, Instant expiresAt) {
	}

}
