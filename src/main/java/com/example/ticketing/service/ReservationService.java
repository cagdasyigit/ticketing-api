package com.example.ticketing.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.ReservationProperties;
import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.IdempotencyKey;
import com.example.ticketing.domain.Reservation;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.PageResponse;
import com.example.ticketing.dto.ReservationRequest;
import com.example.ticketing.dto.ReservationResponse;
import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.enums.ReservationStatus;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ResourceNotFoundException;
import com.example.ticketing.metrics.ReservationOutcome;
import com.example.ticketing.metrics.TicketingMetrics;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.security.ActorContext;

/**
 * Reservation lifecycle: hold seats (PENDING), confirm them (CONFIRMED), or
 * release them
 * (CANCELLED).
 *
 * No-oversell rests on two things: seats are claimed with a single conditional
 * UPDATE on
 * the event row ({@code reserved_seats + n <= capacity}), and every status
 * transition is a
 * conditional UPDATE on the reservation (compare-and-set), so a race produces
 * exactly one
 * winner and seats are released exactly once.
 *
 * Authorization: any authenticated user may hold seats; the holder (or an
 * admin)
 * confirms; the holder, the event's organizer or an admin may cancel. The
 * organizer can
 * therefore see and release bookings on their event but cannot confirm them.
 */
@Service
public class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    private static final String RESOURCE_TYPE = "RESERVATION";

    private static final Set<String> SORTABLE_PROPERTIES = Set.of("createdAt", "seats");

    /**
     * Audit context for expiries released by the scheduled sweep rather than a
     * request.
     */
    private static final ClientRequestContext SWEEP_CONTEXT = new ClientRequestContext(null,
            "reservation-expiry-sweep");

    private final ReservationRepository reservationRepository;

    private final EventRepository eventRepository;

    private final IdempotencyService idempotencyService;

    private final AuditService auditService;

    private final TicketingMetrics metrics;

    private final ReservationProperties properties;

    private final Clock clock;

    public ReservationService(ReservationRepository reservationRepository, EventRepository eventRepository,
            IdempotencyService idempotencyService, AuditService auditService, TicketingMetrics metrics,
            ReservationProperties properties, Clock clock) {
        this.reservationRepository = reservationRepository;
        this.eventRepository = eventRepository;
        this.idempotencyService = idempotencyService;
        this.auditService = auditService;
        this.metrics = metrics;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Holds seats for a published, not-yet-started event and records the response
     * under the
     * supplied idempotency key, all in one transaction.
     *
     * @param endpoint    request identity used to scope the idempotency key
     * @param requestHash hash of the request payload for reuse detection
     */
    @Transactional
    public Reservation createPending(UUID eventId, ReservationRequest request, ActorContext actor,
            ClientRequestContext context, String endpoint, String idempotencyKey, String requestHash) {
        UUID userId = requireActor(actor);

        // Claim the key first: a racing duplicate must fail on the unique constraint
        // before
        // it does any other work.
        IdempotencyKey record = idempotencyService.start(endpoint, idempotencyKey, userId, requestHash);

        Event event = eventRepository.findById(eventId).orElseThrow(ReservationService::eventNotFound);
        if (!event.isPublished()) {
            // An unpublished event is a 404 for customers; the organizer learns why.
            if (!actor.canManage(event.getOwnerId())) {
                throw eventNotFound();
            }
            throw new ConflictException(ErrorCode.EVENT_NOT_PUBLISHED, "Event is not published");
        }

        Instant now = clock.instant();
        if (!event.getStartsAt().isAfter(now)) {
            throw new ConflictException(ErrorCode.EVENT_ALREADY_STARTED, "Event has already started");
        }
        validateSeats(request.seats());

        if (eventRepository.claimSeats(eventId, request.seats()) == 0) {
            int available = eventRepository.findById(eventId).map(Event::seatsAvailable).orElse(0);
            metrics.reservation(ReservationOutcome.INSUFFICIENT_SEATS);
            throw new ConflictException(ErrorCode.INSUFFICIENT_SEATS,
                    "Only " + available + " seat(s) available");
        }

        Reservation reservation = Reservation.hold(eventId, userId, request.seats(), now,
                now.plus(properties.getPendingTtl()));
        reservationRepository.saveAndFlush(reservation);
        metrics.reservation(ReservationOutcome.CREATED);

        auditService.record(userId, AuditAction.RESERVATION_CREATED, RESOURCE_TYPE, reservation.getId().toString(),
                context);
        idempotencyService.complete(record, HttpStatus.CREATED.value(), ReservationResponse.from(reservation));
        return reservation;
    }

    /**
     * PENDING -> CONFIRMED. The holder confirms their own hold, or an admin does it
     * for
     * them; the event's organizer can see and cancel bookings but deliberately
     * cannot
     * confirm them.
     */
    @Transactional
    public ReservationResponse confirm(UUID reservationId, ActorContext actor, ClientRequestContext context) {
        UUID actorId = requireActor(actor);
        Reservation reservation = loadReservation(reservationId);
        if (!actor.isAdmin() && !actor.isOwner(reservation.getUserId())) {
            throw new AccessDeniedException("Only the holder of a reservation may confirm it");
        }

        if (reservationRepository.confirmIfPending(reservationId, ReservationStatus.PENDING,
                ReservationStatus.CONFIRMED, clock.instant()) == 0) {
            Reservation current = loadReservation(reservationId);
            if (current.getStatus() == ReservationStatus.PENDING) {
                metrics.reservation(ReservationOutcome.EXPIRED);
                throw new ConflictException(ErrorCode.RESERVATION_EXPIRED,
                        "Reservation expired before it was confirmed");
            }
            metrics.reservation(ReservationOutcome.INVALID_STATE);
            throw new ConflictException(ErrorCode.RESERVATION_INVALID_STATE,
                    "Reservation is " + current.getStatus() + " and cannot be confirmed");
        }

        auditService.record(actorId, AuditAction.RESERVATION_CONFIRMED, RESOURCE_TYPE, reservationId.toString(),
                context);
        return ReservationResponse.from(loadReservation(reservationId));
    }

    /**
     * PENDING -> CANCELLED, releasing the held seats. Allowed for the holder, the
     * event's
     * organizer or an admin; an already expired hold may be cancelled too because
     * the
     * conditional update keys on status alone.
     */
    @Transactional
    public ReservationResponse cancel(UUID reservationId, ActorContext actor, ClientRequestContext context) {
        UUID actorId = requireActor(actor);
        Reservation reservation = loadReservation(reservationId);
        Event event = eventRepository.findById(reservation.getEventId())
                .orElseThrow(ReservationService::eventNotFound);
        boolean allowed = actor.isAdmin() || actor.isOwner(reservation.getUserId())
                || actor.isOwner(event.getOwnerId());
        if (!allowed) {
            throw new AccessDeniedException("You may only cancel your own reservations");
        }

        if (reservationRepository.cancelIfPending(reservationId, ReservationStatus.PENDING,
                ReservationStatus.CANCELLED) == 0) {
            Reservation current = loadReservation(reservationId);
            metrics.reservation(ReservationOutcome.INVALID_STATE);
            throw new ConflictException(ErrorCode.RESERVATION_INVALID_STATE,
                    "Reservation is " + current.getStatus() + " and cannot be cancelled");
        }
        // Only reached by the one caller that won the transition, so seats go back
        // once.
        eventRepository.releaseSeats(reservation.getEventId(), reservation.getSeats());

        auditService.record(actorId, AuditAction.RESERVATION_CANCELLED, RESOURCE_TYPE, reservationId.toString(),
                context);
        return ReservationResponse.from(loadReservation(reservationId));
    }

    /** Readable by the holder and by admins. */
    @Transactional(readOnly = true)
    public ReservationResponse getById(UUID reservationId, ActorContext actor) {
        Reservation reservation = loadReservation(reservationId);
        if (!actor.isAdmin() && !actor.isOwner(reservation.getUserId())) {
            throw new AccessDeniedException("You may only read your own reservations");
        }
        return ReservationResponse.from(reservation);
    }

    /**
     * Organizer (own event) or admin list of an event's reservations, optionally by
     * status.
     */
    @Transactional(readOnly = true)
    public PageResponse<ReservationResponse> listByEvent(UUID eventId, @Nullable ReservationStatus status,
            Pageable pageable, ActorContext actor) {
        Event event = eventRepository.findById(eventId).orElseThrow(ReservationService::eventNotFound);
        if (!actor.canManage(event.getOwnerId())) {
            throw new AccessDeniedException(
                    "You may only list reservations for your own events");
        }
        validateSort(pageable);
        var page = status == null ? reservationRepository.findByEventId(eventId, pageable)
                : reservationRepository.findByEventIdAndStatus(eventId, status, pageable);
        return PageResponse.from(page.map(ReservationResponse::from));
    }

    /**
     * Releases seats held by PENDING reservations whose hold window has passed.
     * Safe to run
     * concurrently with confirm/cancel and with other instances: each expiry is a
     * conditional update, so the loser simply skips.
     */
    @Scheduled(fixedDelayString = "${app.reservations.expiry-sweep-interval:PT1M}")
    @Transactional
    public int expireOverdueReservations() {
        Instant now = clock.instant();
        List<Reservation> overdue = reservationRepository.findByStatusAndExpiresAtBefore(ReservationStatus.PENDING,
                now);
        int expired = 0;
        for (Reservation reservation : overdue) {
            UUID reservationId = reservation.getId();
            if (reservationRepository.cancelIfExpired(reservationId, ReservationStatus.PENDING,
                    ReservationStatus.CANCELLED, now) == 0) {
                // Confirmed or cancelled while we were looking at it.
                continue;
            }
            eventRepository.releaseSeats(reservation.getEventId(), reservation.getSeats());
            auditService.record(null, AuditAction.RESERVATION_EXPIRED, RESOURCE_TYPE, reservationId.toString(),
                    SWEEP_CONTEXT);
            expired++;
        }
        if (expired > 0) {
            log.info("Expired {} overdue reservation(s)", expired);
        }
        return expired;
    }

    private Reservation loadReservation(UUID reservationId) {
        return reservationRepository.findById(reservationId).orElseThrow(() -> new ResourceNotFoundException(
                ErrorCode.RESERVATION_NOT_FOUND, "Reservation not found"));
    }

    private void validateSeats(int seats) {
        int max = properties.getMaxSeatsPerReservation();
        if (seats < 1 || seats > max) {
            throw new BadRequestException("seats must be between 1 and " + max);
        }
    }

    private static void validateSort(Pageable pageable) {
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE_PROPERTIES.contains(order.getProperty())) {
                throw new BadRequestException("Unsupported sort property: " + order.getProperty());
            }
        }
    }

    private static UUID requireActor(ActorContext actor) {
        UUID userId = actor.userId();
        if (userId == null) {
            throw new AccessDeniedException("Authentication required");
        }
        return userId;
    }

    private static ResourceNotFoundException eventNotFound() {
        return new ResourceNotFoundException(ErrorCode.EVENT_NOT_FOUND, "Event not found");
    }

}
