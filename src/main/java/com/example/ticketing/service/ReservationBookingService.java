package com.example.ticketing.service;

import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import com.example.ticketing.domain.Reservation;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.ReservationRequest;
import com.example.ticketing.dto.ReservationResponse;
import com.example.ticketing.exception.DuplicateIdempotencyKeyException;
import com.example.ticketing.metrics.ReservationOutcome;
import com.example.ticketing.metrics.TicketingMetrics;
import com.example.ticketing.security.ActorContext;

import tools.jackson.databind.json.JsonMapper;

/**
 * Orchestrates the idempotent booking call across transaction boundaries.
 *
 * Deliberately not transactional: the booking attempt must roll back completely
 * (including
 * its idempotency key row) before the stored response can be read back in a
 * fresh
 * transaction. That ordering is what makes a concurrent duplicate see the
 * winner's result
 * instead of a half-written row.
 */
@Service
public class ReservationBookingService {

    private final ReservationService reservationService;

    private final IdempotencyService idempotencyService;

    private final TicketingMetrics metrics;

    private final JsonMapper jsonMapper;

    public ReservationBookingService(ReservationService reservationService, IdempotencyService idempotencyService,
            TicketingMetrics metrics, JsonMapper jsonMapper) {
        this.reservationService = reservationService;
        this.idempotencyService = idempotencyService;
        this.metrics = metrics;
        this.jsonMapper = jsonMapper;
    }

    public BookingOutcome book(UUID eventId, ReservationRequest request, ActorContext actor,
            ClientRequestContext context, String endpoint, String idempotencyKey) {
        String requestHash = idempotencyService.fingerprint(endpoint, request);
        try {
            Reservation reservation = reservationService.createPending(eventId, request, actor, context, endpoint,
                    idempotencyKey, requestHash);
            return new BookingOutcome.Created(reservation);
        } catch (DuplicateIdempotencyKeyException duplicate) {
            UUID userId = actor.userId();
            if (userId == null) {
                throw new AccessDeniedException("Authentication required");
            }
            IdempotencyService.StoredResponse stored = idempotencyService.replay(endpoint, idempotencyKey, userId,
                    requestHash);
            metrics.reservation(ReservationOutcome.REPLAYED);
            return new BookingOutcome.Replayed(stored.status(),
                    jsonMapper.readValue(stored.body(), ReservationResponse.class));
        }
    }

    public sealed interface BookingOutcome {

        /** Freshly created reservation; respond 201 with a Location header. */
        record Created(Reservation reservation) implements BookingOutcome {
        }

        /**
         * Duplicate request answered from the recorded response; same status and body.
         */
        record Replayed(int status, ReservationResponse response) implements BookingOutcome {
        }

    }

}
