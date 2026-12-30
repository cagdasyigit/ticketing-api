package com.example.ticketing.reservation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;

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
import com.example.ticketing.enums.Role;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ResourceNotFoundException;
import com.example.ticketing.metrics.ReservationOutcome;
import com.example.ticketing.metrics.TicketingMetrics;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.security.ActorContext;
import com.example.ticketing.service.IdempotencyService;
import com.example.ticketing.service.ReservationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReservationServiceTest {

        private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

        private static final Duration PENDING_TTL = Duration.ofMinutes(15);

        private static final Instant STARTS_AT = NOW.plus(Duration.ofDays(7));

        private static final Instant ENDS_AT = STARTS_AT.plus(Duration.ofHours(2));

        private static final UUID EVENT_ID = UUID.randomUUID();

        private static final UUID OWNER_ID = UUID.randomUUID();

        private static final UUID CUSTOMER_ID = UUID.randomUUID();

        private static final UUID STRANGER_ID = UUID.randomUUID();

        /**
         * Fixed PENDING hold used by most tests so that assertions can reference one
         * known
         * reservation id.
         */
        private static final Reservation PENDING_RESERVATION = Reservation.hold(EVENT_ID, CUSTOMER_ID, 2, NOW,
                        NOW.plus(PENDING_TTL));

        private static final UUID RESERVATION_ID = PENDING_RESERVATION.getId();

        private static final String ENDPOINT = "POST /api/events/" + EVENT_ID + "/reservations";

        private static final String KEY = "idem-key-1";

        private static final String REQUEST_HASH = "hash";

        private static final ClientRequestContext CLIENT = new ClientRequestContext("127.0.0.1", "test-agent");

        private static final ActorContext OWNER = new ActorContext(OWNER_ID, Set.of(Role.ORGANIZER));

        private static final ActorContext CUSTOMER = new ActorContext(CUSTOMER_ID, Set.of(Role.CUSTOMER));

        private static final ActorContext STRANGER = new ActorContext(STRANGER_ID, Set.of(Role.CUSTOMER));

        private static final ActorContext ADMIN = new ActorContext(UUID.randomUUID(), Set.of(Role.ADMIN));

        private static final ActorContext ANONYMOUS = new ActorContext(null, Set.of());

        @Mock
        private ReservationRepository reservationRepository;

        @Mock
        private EventRepository eventRepository;

        @Mock
        private IdempotencyService idempotencyService;

        @Mock
        private AuditService auditService;

        @Mock
        private TicketingMetrics metrics;

        private ReservationService reservationService;

        @BeforeEach
        void setUp() {
                reservationService = new ReservationService(reservationRepository, eventRepository, idempotencyService,
                                auditService, metrics, new ReservationProperties(), Clock.fixed(NOW, ZoneOffset.UTC));
        }

        @Test
        void createPendingClaimsSeatsAndRecordsTheIdempotentResponse() {
                IdempotencyKey key = key();
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key);
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(eventRepository.claimSeats(EVENT_ID, 3)).thenReturn(1);

                Reservation reservation = reservationService.createPending(EVENT_ID, new ReservationRequest(3),
                                CUSTOMER,
                                CLIENT, ENDPOINT, KEY, REQUEST_HASH);

                assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.PENDING);
                assertThat(reservation.getEventId()).isEqualTo(EVENT_ID);
                assertThat(reservation.getUserId()).isEqualTo(CUSTOMER_ID);
                assertThat(reservation.getSeats()).isEqualTo(3);
                assertThat(reservation.getCreatedAt()).isEqualTo(NOW);
                assertThat(reservation.getExpiresAt()).isEqualTo(NOW.plus(PENDING_TTL));
                verify(reservationRepository).saveAndFlush(reservation);
                verify(auditService).record(CUSTOMER_ID, AuditAction.RESERVATION_CREATED, "RESERVATION",
                                reservation.getId().toString(), CLIENT);
                verify(idempotencyService).complete(eq(key), eq(201), eq(ReservationResponse.from(reservation)));
                verify(metrics).reservation(ReservationOutcome.CREATED);
        }

        @Test
        void createPendingRequiresAuthentication() {
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.createPending(EVENT_ID, new ReservationRequest(1),
                                                ANONYMOUS,
                                                CLIENT, ENDPOINT, KEY, REQUEST_HASH));
                verifyNoInteractions(eventRepository, reservationRepository, idempotencyService);
        }

        @Test
        void createPendingRejectsAnEventThatIsNotPublishedButHidesItFromCustomers() {
                Event unpublished = Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT, 10, NOW);
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(unpublished));

                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, 1))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND));

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> createAs(OWNER, 1))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_NOT_PUBLISHED));
                verify(eventRepository, never()).claimSeats(EVENT_ID, 1);
        }

        @Test
        void createPendingRejectsAnEventThatHasAlreadyStarted() {
                Event event = publishedEvent(10);
                // The same published event, evaluated after its start time has passed.
                ReservationService afterStart = new ReservationService(reservationRepository, eventRepository,
                                idempotencyService, auditService, metrics, new ReservationProperties(),
                                Clock.fixed(STARTS_AT.plusSeconds(1), ZoneOffset.UTC));
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(event));

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> afterStart.createPending(EVENT_ID, new ReservationRequest(1),
                                                CUSTOMER, CLIENT,
                                                ENDPOINT, KEY, REQUEST_HASH))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_ALREADY_STARTED));
                verify(eventRepository, never()).claimSeats(any(), anyInt());
        }

        @Test
        void createPendingRejectsMoreSeatsThanTheBusinessLimit() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(100)));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, 6))
                                .withMessageContaining("between 1 and 5");
                verify(eventRepository, never()).claimSeats(any(), anyInt());
        }

        @Test
        void createPendingReportsInsufficientSeatsWhenTheClaimLoses() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(eventRepository.claimSeats(EVENT_ID, 4)).thenReturn(0);

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, 4))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.INSUFFICIENT_SEATS));
                verify(reservationRepository, never()).saveAndFlush(any());
                verify(idempotencyService, never()).complete(any(), anyInt(), any());
                verify(metrics).reservation(ReservationOutcome.INSUFFICIENT_SEATS);
        }

        @Test
        void createPendingReportsAMissingEventAsNotFound() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.empty());

                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, 1))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND));
        }

        @Test
        void confirmMovesAPendingReservationToConfirmedForItsHolder() {
                Reservation reservation = pendingReservation(2);
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(reservation));
                when(reservationRepository.confirmIfPending(RESERVATION_ID, ReservationStatus.PENDING,
                                ReservationStatus.CONFIRMED, NOW)).thenReturn(1);

                ReservationResponse response = reservationService.confirm(RESERVATION_ID, CUSTOMER, CLIENT);

                assertThat(response.id()).isEqualTo(RESERVATION_ID);
                verify(auditService).record(CUSTOMER_ID, AuditAction.RESERVATION_CONFIRMED, "RESERVATION",
                                RESERVATION_ID.toString(), CLIENT);
        }

        @Test
        void confirmIsRefusedToTheEventOrganizerAndToStrangers() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));

                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.confirm(RESERVATION_ID, OWNER, CLIENT));
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.confirm(RESERVATION_ID, STRANGER, CLIENT));
                verify(reservationRepository, never()).confirmIfPending(any(), any(), any(), any());
                verifyNoInteractions(auditService);
        }

        @Test
        void confirmAllowsAdmins() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(reservationRepository.confirmIfPending(eq(RESERVATION_ID), eq(ReservationStatus.PENDING),
                                eq(ReservationStatus.CONFIRMED), any())).thenReturn(1);

                reservationService.confirm(RESERVATION_ID, ADMIN, CLIENT);

                verify(auditService).record(ADMIN.userId(), AuditAction.RESERVATION_CONFIRMED, "RESERVATION",
                                RESERVATION_ID.toString(), CLIENT);
        }

        @Test
        void confirmOfAnExpiredHoldReportsExpiry() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                // The conditional update matched nothing: the row is still PENDING but past its
                // hold.
                when(reservationRepository.confirmIfPending(eq(RESERVATION_ID), any(), any(), any())).thenReturn(0);

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> reservationService.confirm(RESERVATION_ID, CUSTOMER, CLIENT))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.RESERVATION_EXPIRED));
                verifyNoInteractions(auditService);
                verify(metrics).reservation(ReservationOutcome.EXPIRED);
        }

        @Test
        void confirmOfAnAlreadyTransitionedReservationReportsInvalidState() {
                Reservation terminal = mock(Reservation.class);
                when(terminal.getStatus()).thenReturn(ReservationStatus.CANCELLED);
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(PENDING_RESERVATION))
                                .thenReturn(Optional.of(terminal));
                when(reservationRepository.confirmIfPending(eq(RESERVATION_ID), any(), any(), any())).thenReturn(0);

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> reservationService.confirm(RESERVATION_ID, CUSTOMER, CLIENT))
                                .satisfies(ex -> assertThat(ex.errorCode())
                                                .isEqualTo(ErrorCode.RESERVATION_INVALID_STATE));
                verifyNoInteractions(auditService);
                verify(metrics).reservation(ReservationOutcome.INVALID_STATE);
        }

        @Test
        void cancelByTheHolderReleasesTheHeldSeatsExactlyOnce() {
                Reservation reservation = pendingReservation(3);
                UUID reservationId = reservation.getId();
                when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(reservation));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(reservationRepository.cancelIfPending(reservationId, ReservationStatus.PENDING,
                                ReservationStatus.CANCELLED)).thenReturn(1);

                ReservationResponse response = reservationService.cancel(reservationId, CUSTOMER, CLIENT);

                assertThat(response.seats()).isEqualTo(3);
                verify(eventRepository).releaseSeats(EVENT_ID, 3);
                verify(auditService).record(CUSTOMER_ID, AuditAction.RESERVATION_CANCELLED, "RESERVATION",
                                reservationId.toString(), CLIENT);
        }

        @Test
        void cancelIsAlsoAllowedForTheEventOrganizerAndAdmins() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(reservationRepository.cancelIfPending(eq(RESERVATION_ID), any(), any())).thenReturn(1);

                reservationService.cancel(RESERVATION_ID, OWNER, CLIENT);
                reservationService.cancel(RESERVATION_ID, ADMIN, CLIENT);

                verify(eventRepository, times(2)).releaseSeats(EVENT_ID, 2);
        }

        @Test
        void cancelIsRefusedToUnrelatedUsers() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));

                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.cancel(RESERVATION_ID, STRANGER, CLIENT));
                verify(reservationRepository, never()).cancelIfPending(any(), any(), any());
                verify(eventRepository, never()).releaseSeats(any(), anyInt());
        }

        @Test
        void cancelOfATerminalReservationReportsInvalidStateAndReleasesNothing() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(reservationRepository.cancelIfPending(eq(RESERVATION_ID), any(), any())).thenReturn(0);

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> reservationService.cancel(RESERVATION_ID, CUSTOMER, CLIENT))
                                .satisfies(ex -> assertThat(ex.errorCode())
                                                .isEqualTo(ErrorCode.RESERVATION_INVALID_STATE));
                verify(eventRepository, never()).releaseSeats(any(), anyInt());
                verifyNoInteractions(auditService);
                verify(metrics).reservation(ReservationOutcome.INVALID_STATE);
        }

        @Test
        void getByIdIsReadableByTheHolderAndAdminsOnly() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(PENDING_RESERVATION));

                assertThat(reservationService.getById(RESERVATION_ID, CUSTOMER).id()).isEqualTo(RESERVATION_ID);
                assertThat(reservationService.getById(RESERVATION_ID, ADMIN).id()).isEqualTo(RESERVATION_ID);
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.getById(RESERVATION_ID, OWNER));
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.getById(RESERVATION_ID, STRANGER));
        }

        @Test
        void getByIdReportsAMissingReservationAsNotFound() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.empty());

                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> reservationService.getById(RESERVATION_ID, CUSTOMER))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.RESERVATION_NOT_FOUND));
        }

        @Test
        void listByEventIsScopedToTheEventsOrganizer() {
                Reservation reservation = pendingReservation(2);
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(reservationRepository.findByEventId(eq(EVENT_ID), any()))
                                .thenReturn(new PageImpl<>(List.of(reservation)));
                PageRequest pageable = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"));

                PageResponse<ReservationResponse> page = reservationService.listByEvent(EVENT_ID, null, pageable,
                                OWNER);

                assertThat(page.content()).hasSize(1);
                assertThat(page.content().getFirst().id()).isEqualTo(RESERVATION_ID);
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.listByEvent(EVENT_ID, null, pageable, CUSTOMER));
        }

        @Test
        void listByEventFiltersByStatusWhenAsked() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));
                when(reservationRepository.findByEventIdAndStatus(eq(EVENT_ID), eq(ReservationStatus.PENDING), any()))
                                .thenReturn(new PageImpl<>(List.of(pendingReservation(2))));

                PageResponse<ReservationResponse> page = reservationService.listByEvent(EVENT_ID,
                                ReservationStatus.PENDING,
                                PageRequest.of(0, 20, Sort.by("createdAt")), OWNER);

                assertThat(page.content()).hasSize(1);
                verify(reservationRepository, never()).findByEventId(any(), any());
        }

        @Test
        void listByEventRejectsUnsupportedSortProperties() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent(10)));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> reservationService.listByEvent(EVENT_ID, null,
                                                PageRequest.of(0, 20, Sort.by("expiresAt")), OWNER))
                                .withMessageContaining("expiresAt");
        }

        @Test
        void expireOverdueReservationsReleasesSeatsAndAudits() {
                Reservation overdue = pendingReservation(2);
                when(reservationRepository.findByStatusAndExpiresAtBefore(ReservationStatus.PENDING, NOW))
                                .thenReturn(List.of(overdue));
                when(reservationRepository.cancelIfExpired(RESERVATION_ID, ReservationStatus.PENDING,
                                ReservationStatus.CANCELLED, NOW)).thenReturn(1);

                int expired = reservationService.expireOverdueReservations();

                assertThat(expired).isEqualTo(1);
                verify(eventRepository).releaseSeats(EVENT_ID, 2);
                verify(auditService).record(isNull(), eq(AuditAction.RESERVATION_EXPIRED), eq("RESERVATION"),
                                eq(RESERVATION_ID.toString()), any());
        }

        @Test
        void expireOverdueReservationsSkipsRowsThatWereConfirmedOrCancelledConcurrently() {
                when(reservationRepository.findByStatusAndExpiresAtBefore(ReservationStatus.PENDING, NOW))
                                .thenReturn(List.of(pendingReservation(2)));
                when(reservationRepository.cancelIfExpired(eq(RESERVATION_ID), any(), any(), any())).thenReturn(0);

                int expired = reservationService.expireOverdueReservations();

                assertThat(expired).isZero();
                verify(eventRepository, never()).releaseSeats(any(), anyInt());
                verifyNoInteractions(auditService);
        }

        private Reservation createAs(ActorContext actor, int seats) {
                when(idempotencyService.start(ENDPOINT, KEY, actor.userId(), REQUEST_HASH)).thenReturn(key());
                return reservationService.createPending(EVENT_ID, new ReservationRequest(seats), actor, CLIENT,
                                ENDPOINT, KEY,
                                REQUEST_HASH);
        }

        private static IdempotencyKey key() {
                return IdempotencyKey.inProgress(KEY, ENDPOINT, CUSTOMER_ID, REQUEST_HASH, NOW,
                                NOW.plus(Duration.ofHours(24)));
        }

        private static Event publishedEvent(int capacity) {
                Event event = Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT, capacity, NOW);
                event.publish(NOW);
                return event;
        }

        private static Reservation pendingReservation(int seats) {
                return seats == 2 ? PENDING_RESERVATION
                                : Reservation.hold(EVENT_ID, CUSTOMER_ID, seats, NOW, NOW.plus(PENDING_TTL));
        }

}
