package com.example.ticketing.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.config.IdempotencyProperties;
import com.example.ticketing.domain.IdempotencyKey;
import com.example.ticketing.enums.IdempotencyStatus;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.DuplicateIdempotencyKeyException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.repository.IdempotencyKeyRepository;

import tools.jackson.databind.json.JsonMapper;

/**
 * Records the response of an idempotent POST so a retry returns the original
 * result
 * instead of performing the operation twice.
 *
 * Mechanics: the key row is inserted inside the business transaction, so it
 * either commits
 * with the operation or rolls back with it. A concurrent duplicate loses on the
 * unique
 * constraint of (user, endpoint, key) and is handled by replaying the committed
 * row.
 * Failed requests therefore release their key and may be retried.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    private final IdempotencyKeyRepository repository;

    private final Clock clock;

    private final IdempotencyProperties properties;

    private final JsonMapper jsonMapper;

    public IdempotencyService(IdempotencyKeyRepository repository, Clock clock, IdempotencyProperties properties,
            JsonMapper jsonMapper) {
        this.repository = repository;
        this.clock = clock;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Stable hash of the endpoint and request payload; used to detect key reuse.
     */
    public String fingerprint(String endpoint, Object payload) {
        return sha256Hex(endpoint + "\n" + jsonMapper.writeValueAsString(payload));
    }

    /**
     * Claims the key for this request. Throws
     * {@link DuplicateIdempotencyKeyException} when
     * the scope is already taken, which means the caller must roll back and replay.
     */
    @Transactional
    public IdempotencyKey start(String endpoint, String key, UUID userId, String requestHash) {
        Instant now = clock.instant();
        // A previous use whose TTL has passed is free again.
        repository.deleteExpired(userId, endpoint, key, now);
        IdempotencyKey record = IdempotencyKey.inProgress(key, endpoint, userId, requestHash, now,
                now.plus(properties.getTtl()));
        try {
            return repository.saveAndFlush(record);
        } catch (DataIntegrityViolationException ex) {
            log.debug("Idempotency key already recorded: endpoint={}", endpoint);
            throw new DuplicateIdempotencyKeyException();
        }
    }

    /**
     * Stores the outcome so later retries of the same key can be answered from the
     * row.
     */
    @Transactional
    public void complete(IdempotencyKey record, int responseStatus, Object body) {
        String bodyJson = jsonMapper.writeValueAsString(body);
        record.complete(responseStatus, bodyJson, sha256Hex(bodyJson));
        repository.saveAndFlush(record);
    }

    /**
     * Looks up the response recorded for a previously used key. A different payload
     * under
     * the same key is a client bug (409), an unfinished row means a request is
     * genuinely
     * still in flight for the same key (409).
     */
    @Transactional(readOnly = true)
    public StoredResponse replay(String endpoint, String key, UUID userId, String requestHash) {
        IdempotencyKey record = repository.findByUserIdAndEndpointAndKey(userId, endpoint, key)
                .orElseThrow(() -> new ConflictException(ErrorCode.IDEMPOTENCY_IN_PROGRESS,
                        "A request with this Idempotency-Key is still in progress"));
        if (!record.getRequestHash().equals(requestHash)) {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "Idempotency-Key was already used with a different request");
        }
        if (record.getStatus() != IdempotencyStatus.COMPLETED || record.getResponseStatus() == null
                || record.getResponseBody() == null) {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_IN_PROGRESS,
                    "A request with this Idempotency-Key is still in progress");
        }
        return new StoredResponse(record.getResponseStatus(), record.getResponseBody());
    }

    static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by the JLS", ex);
        }
    }

    public record StoredResponse(int status, String body) {
    }

}
