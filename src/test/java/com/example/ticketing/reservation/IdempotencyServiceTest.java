package com.example.ticketing.reservation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import com.example.ticketing.config.IdempotencyProperties;
import com.example.ticketing.domain.IdempotencyKey;
import com.example.ticketing.enums.IdempotencyStatus;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.DuplicateIdempotencyKeyException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.repository.IdempotencyKeyRepository;
import com.example.ticketing.service.IdempotencyService;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    private static final Duration TTL = Duration.ofHours(24);

    private static final UUID USER_ID = UUID.randomUUID();

    private static final String ENDPOINT = "POST /api/events/" + UUID.randomUUID() + "/reservations";

    private static final String KEY = "idem-key-1";

    private static final String PAYLOAD_HASH = "payload-hash";

    @Mock
    private IdempotencyKeyRepository repository;

    private IdempotencyService idempotencyService;

    @BeforeEach
    void setUp() {
        idempotencyService = new IdempotencyService(repository, Clock.fixed(NOW, ZoneOffset.UTC),
                new IdempotencyProperties(), JsonMapper.builder().build());
    }

    @Test
    void fingerprintIsStableForEqualPayloadsAndChangesWithTheContent() {
        String first = idempotencyService.fingerprint(ENDPOINT, new Payload(2));
        String same = idempotencyService.fingerprint(ENDPOINT, new Payload(2));
        String otherSeats = idempotencyService.fingerprint(ENDPOINT, new Payload(3));
        String otherEndpoint = idempotencyService.fingerprint("POST /api/events/other/reservations", new Payload(2));

        assertThat(first).hasSize(64).isEqualTo(same);
        assertThat(otherSeats).isNotEqualTo(first);
        assertThat(otherEndpoint).isNotEqualTo(first);
    }

    @Test
    void startClearsExpiredKeysAndRecordsAnInProgressRowWithTheConfiguredTtl() {
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        IdempotencyKey saved = idempotencyService.start(ENDPOINT, KEY, USER_ID, PAYLOAD_HASH);

        assertThat(saved.getKey()).isEqualTo(KEY);
        assertThat(saved.getEndpoint()).isEqualTo(ENDPOINT);
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getRequestHash()).isEqualTo(PAYLOAD_HASH);
        assertThat(saved.getStatus()).isEqualTo(IdempotencyStatus.IN_PROGRESS);
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getTtl()).isEqualTo(NOW.plus(TTL));
        verify(repository).deleteExpired(USER_ID, ENDPOINT, KEY, NOW);
        verify(repository).saveAndFlush(saved);
    }

    @Test
    void startReportsADuplicateWhenTheScopeIsTaken() {
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("unique"));

        assertThatExceptionOfType(DuplicateIdempotencyKeyException.class)
                .isThrownBy(() -> idempotencyService.start(ENDPOINT, KEY, USER_ID, PAYLOAD_HASH));
    }

    @Test
    void completeStoresTheStatusAndSerialisedBody() {
        IdempotencyKey record = newRecord();
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        idempotencyService.complete(record, 201, new Payload(2));

        assertThat(record.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
        assertThat(record.getResponseStatus()).isEqualTo(201);
        assertThat(record.getResponseBody()).isEqualTo("{\"seats\":2}");
        assertThat(record.getResponseHash()).hasSize(64);
        verify(repository).saveAndFlush(record);
    }

    @Test
    void replayReturnsTheStoredResponseForTheSamePayload() {
        IdempotencyKey record = newRecord();
        record.complete(201, "{\"seats\":2}", "body-hash");
        when(repository.findByUserIdAndEndpointAndKey(USER_ID, ENDPOINT, KEY)).thenReturn(Optional.of(record));

        IdempotencyService.StoredResponse replay = idempotencyService.replay(ENDPOINT, KEY, USER_ID, PAYLOAD_HASH);

        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo("{\"seats\":2}");
    }

    @Test
    void replayRejectsTheSameKeyUsedWithADifferentPayload() {
        IdempotencyKey record = newRecord();
        record.complete(201, "{\"seats\":2}", "body-hash");
        when(repository.findByUserIdAndEndpointAndKey(USER_ID, ENDPOINT, KEY)).thenReturn(Optional.of(record));

        assertThatExceptionOfType(ConflictException.class)
                .isThrownBy(() -> idempotencyService.replay(ENDPOINT, KEY, USER_ID, "other-payload"))
                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
    }

    @Test
    void replayReportsARequestStillInProgress() {
        IdempotencyKey inFlight = newRecord();
        when(repository.findByUserIdAndEndpointAndKey(USER_ID, ENDPOINT, KEY)).thenReturn(Optional.of(inFlight));

        assertThatExceptionOfType(ConflictException.class)
                .isThrownBy(() -> idempotencyService.replay(ENDPOINT, KEY, USER_ID, PAYLOAD_HASH))
                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_IN_PROGRESS));
    }

    @Test
    void replayWithoutARecordMeansTheWinnerHasNotCommittedYet() {
        when(repository.findByUserIdAndEndpointAndKey(USER_ID, ENDPOINT, KEY)).thenReturn(Optional.empty());

        assertThatExceptionOfType(ConflictException.class)
                .isThrownBy(() -> idempotencyService.replay(ENDPOINT, KEY, USER_ID, PAYLOAD_HASH))
                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_IN_PROGRESS));
    }

    private static IdempotencyKey newRecord() {
        return IdempotencyKey.inProgress(KEY, ENDPOINT, USER_ID, PAYLOAD_HASH, NOW, NOW.plus(TTL));
    }

    private record Payload(int seats) {
    }

}
