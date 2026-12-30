package com.example.ticketing.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.IdempotencyKey;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findByUserIdAndEndpointAndKey(UUID userId, String endpoint, String key);

    /** Frees keys whose TTL has passed so they can be used again. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            delete from IdempotencyKey k
             where k.userId = :userId
               and k.endpoint = :endpoint
               and k.key = :key
               and k.ttl <= :now
            """)
    int deleteExpired(@Param("userId") UUID userId, @Param("endpoint") String endpoint, @Param("key") String key,
            @Param("now") Instant now);

}
