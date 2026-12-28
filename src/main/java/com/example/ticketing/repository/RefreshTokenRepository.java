package com.example.ticketing.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.RefreshToken;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

	Optional<RefreshToken> findByTokenHash(String tokenHash);

	/**
	 * Revokes the token only if it is still active. The {@code revoked_at is null} predicate
	 * makes the rotation atomic: of two concurrent refreshes presenting the same token, only
	 * one can update a row, the loser gets {@code 0}.
	 */
	@Transactional
	@Modifying(flushAutomatically = true)
	@Query("""
			update RefreshToken t
			   set t.revokedAt = :now,
			       t.replacedByHash = :replacementHash
			 where t.tokenHash = :tokenHash
			   and t.revokedAt is null
			""")
	int revokeIfActive(@Param("tokenHash") String tokenHash, @Param("now") Instant now,
			@Param("replacementHash") String replacementHash);

	/** Revokes every still-active token issued from the same login. */
	@Transactional
	@Modifying(flushAutomatically = true)
	@Query("""
			update RefreshToken t
			   set t.revokedAt = :now
			 where t.familyId = :familyId
			   and t.revokedAt is null
			""")
	int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

}
