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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.ReservationProperties;
import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.IdempotencyKey;
import com.example.ticketing.domain.Reservation;
import com.example.ticketing.domain.ReservationSeat;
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
import com.example.ticketing.exception.SeatUnavailableException;
import com.example.ticketing.metrics.ReservationOutcome;
import com.example.ticketing.metrics.TicketingMetrics;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.ReservationRepository;
import com.example.ticketing.repository.ReservationSeatRepository;
import com.example.ticketing.seats.SeatMap;
import com.example.ticketing.security.ActorContext;
import com.example.ticketing.service.IdempotencyService;
import com.example.ticketing.service.ReservationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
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

        /** One row "A" with ten seats, the grid most tests book from. */
        private static final SeatMap GRID = new SeatMap(List.of("A"), 10);

        /** Fixed PENDING hold used by the confirm/cancel tests. */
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
        private ReservationSeatRepository reservationSeatRepository;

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
                reservationService = new ReservationService(reservationRepository, reservationSeatRepository,
                                eventRepository, idempotencyService, auditService, metrics, new ReservationProperties(),
                                Clock.fixed(NOW, ZoneOffset.UTC));
        }

        @Test
        void createPendingHoldsTheSeatsAndRecordsTheIdempotentResponse() {
                IdempotencyKey key = key();
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key);
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationSeatRepository.findTaken(EVENT_ID, List.of("A1", "A2", "A3"))).thenReturn(List.of());

                ReservationResponse response = reservationService.createPending(EVENT_ID,
                                new ReservationRequest(List.of("A1", "A2", "A3")), CUSTOMER, CLIENT, ENDPOINT, KEY,
                                REQUEST_HASH);

                assertThat(response.status()).isEqualTo(ReservationStatus.PENDING);
                assertThat(response.eventId()).isEqualTo(EVENT_ID);
                assertThat(response.userId()).isEqualTo(CUSTOMER_ID);
                assertThat(response.seats()).isEqualTo(3);
                assertThat(response.seatNumbers()).containsExactly("A1", "A2", "A3");
                assertThat(response.createdAt()).isEqualTo(NOW);
                assertThat(response.expiresAt()).isEqualTo(NOW.plus(PENDING_TTL));

                ArgumentCaptor<Reservation> savedReservation = ArgumentCaptor.forClass(Reservation.class);
                verify(reservationRepository).saveAndFlush(savedReservation.capture());
                assertThat(savedReservation.getValue().getSeats()).isEqualTo(3);
                assertThat(savedReservation.getValue().getExpiresAt()).isEqualTo(NOW.plus(PENDING_TTL));

                List<ReservationSeat> heldSeats = capturedSeats();
                assertThat(heldSeats).extracting(ReservationSeat::getSeatNo).containsExactly("A1", "A2", "A3");
                assertThat(heldSeats).allSatisfy(seat -> {
                        assertThat(seat.getEventId()).isEqualTo(EVENT_ID);
                        assertThat(seat.getReservationId()).isEqualTo(response.id());
                });

                verify(auditService).record(CUSTOMER_ID, AuditAction.RESERVATION_CREATED, "RESERVATION",
                                response.id().toString(), CLIENT);
                verify(idempotencyService).complete(eq(key), eq(201), eq(response));
                verify(metrics).reservation(ReservationOutcome.CREATED);
        }

        @Test
        void createPendingNormalisesSeatLabels() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationSeatRepository.findTaken(EVENT_ID, List.of("A1", "A5"))).thenReturn(List.of());

                ReservationResponse response = reservationService.createPending(EVENT_ID,
                                new ReservationRequest(List.of(" a1", "A5 ")), CUSTOMER, CLIENT, ENDPOINT, KEY,
                                REQUEST_HASH);

                assertThat(response.seatNumbers()).containsExactly("A1", "A5");
                assertThat(capturedSeats()).extracting(ReservationSeat::getSeatNo).containsExactly("A1", "A5");
        }

        @Test
        void createPendingRequiresAuthentication() {
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.createPending(EVENT_ID,
                                                new ReservationRequest(List.of("A1")),
                                                ANONYMOUS, CLIENT, ENDPOINT, KEY, REQUEST_HASH));
                verifyNoInteractions(eventRepository, reservationRepository, reservationSeatRepository,
                                idempotencyService);
        }

        @Test
        void createPendingRejectsAnEventThatIsNotPublishedButHidesItFromCustomers() {
                Event unpublished = Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT, GRID, NOW);
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(unpublished));

                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1")))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND));

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> createAs(OWNER, List.of("A1")))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_NOT_PUBLISHED));
                verifyNoInteractions(reservationSeatRepository);
        }

        @Test
        void createPendingRejectsAnEventThatHasAlreadyStarted() {
                Event event = publishedEvent();
                // The same published event, evaluated after its start time has passed.
                ReservationService afterStart = new ReservationService(reservationRepository, reservationSeatRepository,
                                eventRepository, idempotencyService, auditService, metrics, new ReservationProperties(),
                                Clock.fixed(STARTS_AT.plusSeconds(1), ZoneOffset.UTC));
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(event));

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> afterStart.createPending(EVENT_ID,
                                                new ReservationRequest(List.of("A1")), CUSTOMER,
                                                CLIENT, ENDPOINT, KEY, REQUEST_HASH))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_ALREADY_STARTED));
                verifyNoInteractions(reservationSeatRepository);
        }

        @Test
        void createPendingRejectsAnEmptySeatList() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of()))
                                .withMessageContaining("must not be empty");
                verifyNoInteractions(reservationSeatRepository);
        }

        @Test
        void createPendingRejectsMoreSeatsThanTheBusinessLimit() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1", "A2", "A3", "A4", "A5", "A6")))
                                .withMessageContaining("at most 5 seats");
                verifyNoInteractions(reservationSeatRepository);
        }

        @Test
        void createPendingRejectsASeatThatIsNotInTheEventsGrid() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1", "B2")))
                                .withMessageContaining("B2");
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A11")))
                                .withMessageContaining("A11");
                verifyNoInteractions(reservationSeatRepository);
        }

        @Test
        void createPendingRejectsADuplicateSeatInTheRequest() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));

                // "a1" normalises to A1, so the second entry collides with the first.
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1", "a1")))
                                .withMessageContaining("more than once");
                verifyNoInteractions(reservationSeatRepository);
        }

        @Test
        void createPendingReportsASeatThatIsAlreadyHeld() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationSeatRepository.findTaken(EVENT_ID, List.of("A1", "A2")))
                                .thenReturn(List.of("A2"));

                assertThatExceptionOfType(SeatUnavailableException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1", "A2")))
                                .satisfies(ex -> {
                                        assertThat(ex.errorCode()).isEqualTo(ErrorCode.SEAT_UNAVAILABLE);
                                        assertThat(ex.unavailableSeats()).containsExactly("A2");
                                });

                verify(reservationRepository, never()).saveAndFlush(any());
                verify(reservationSeatRepository, never()).saveAllAndFlush(any());
                verify(metrics).reservation(ReservationOutcome.SEATS_UNAVAILABLE);
        }

        @Test
        void createPendingReportsARaceOnTheUniqueConstraintAsSeatUnavailable() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationSeatRepository.findTaken(EVENT_ID, List.of("A1"))).thenReturn(List.of());
                when(reservationSeatRepository.saveAllAndFlush(any()))
                                .thenThrow(new DataIntegrityViolationException("uq_reservation_seats_event_seat"));

                assertThatExceptionOfType(SeatUnavailableException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1")))
                                .satisfies(ex -> {
                                        assertThat(ex.errorCode()).isEqualTo(ErrorCode.SEAT_UNAVAILABLE);
                                        // No seat list: the transaction is gone, the booking service names them in a
                                        // fresh read.
                                        assertThat(ex.unavailableSeats()).isEmpty();
                                });

                verify(metrics).reservation(ReservationOutcome.SEATS_UNAVAILABLE);
                verify(idempotencyService, never()).complete(any(), any(Integer.class), any());
        }

        @Test
        void createPendingReportsAMissingEventAsNotFound() {
                when(idempotencyService.start(ENDPOINT, KEY, CUSTOMER_ID, REQUEST_HASH)).thenReturn(key());
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.empty());

                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> createAs(CUSTOMER, List.of("A1")))
                                .satisfies(ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND));
        }

        @Test
        void takenSeatsAsksTheSeatRepositoryForTheRequestedLabels() {
                when(reservationSeatRepository.findTaken(EVENT_ID, List.of("A1", "A2"))).thenReturn(List.of("A2"));

                assertThat(reservationService.takenSeats(EVENT_ID, List.of("A1", "A2"))).containsExactly("A2");
                assertThat(reservationService.takenSeats(EVENT_ID, List.of())).isEmpty();
        }

        @Test
        void confirmMovesAPendingReservationToConfirmedForItsHolder() {
                Reservation reservation = pendingReservation(2);
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(reservation));
                when(reservationRepository.confirmIfPending(RESERVATION_ID, ReservationStatus.PENDING,
                                ReservationStatus.CONFIRMED, NOW)).thenReturn(1);
                when(reservationSeatRepository.findSeatNosByReservationId(RESERVATION_ID))
                                .thenReturn(List.of("A1", "A2"));

                ReservationResponse response = reservationService.confirm(RESERVATION_ID, CUSTOMER, CLIENT);

                assertThat(response.id()).isEqualTo(RESERVATION_ID);
                assertThat(response.seatNumbers()).containsExactly("A1", "A2");
                verify(auditService).record(CUSTOMER_ID, AuditAction.RESERVATION_CONFIRMED, "RESERVATION",
                                RESERVATION_ID.toString(), CLIENT);
                verify(reservationSeatRepository, never()).deleteByReservationId(any());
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
                lenient().when(reservationSeatRepository.findSeatNosByReservationId(RESERVATION_ID))
                                .thenReturn(List.of("A1", "A2"));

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
        void cancelByTheHolderReleasesTheSeatsExactlyOnce() {
                Reservation reservation = pendingReservation(3);
                UUID reservationId = reservation.getId();
                when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(reservation));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationRepository.cancelIfPending(reservationId, ReservationStatus.PENDING,
                                ReservationStatus.CANCELLED)).thenReturn(1);
                when(reservationSeatRepository.findSeatNosByReservationId(reservationId))
                                .thenReturn(List.of("A1", "A2", "A3"));

                ReservationResponse response = reservationService.cancel(reservationId, CUSTOMER, CLIENT);

                assertThat(response.seats()).isEqualTo(3);
                // Deleting the seat rows is what frees the seats, and it happens once.
                verify(reservationSeatRepository).deleteByReservationId(reservationId);
                verify(auditService).record(CUSTOMER_ID, AuditAction.RESERVATION_CANCELLED, "RESERVATION",
                                reservationId.toString(), CLIENT);
        }

        @Test
        void cancelIsAlsoAllowedForTheEventOrganizerAndAdmins() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationRepository.cancelIfPending(eq(RESERVATION_ID), any(), any())).thenReturn(1);
                lenient().when(reservationSeatRepository.findSeatNosByReservationId(RESERVATION_ID))
                                .thenReturn(List.of("A1", "A2"));

                reservationService.cancel(RESERVATION_ID, OWNER, CLIENT);
                reservationService.cancel(RESERVATION_ID, ADMIN, CLIENT);

                verify(reservationSeatRepository, times(2)).deleteByReservationId(RESERVATION_ID);
        }

        @Test
        void cancelIsRefusedToUnrelatedUsers() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));

                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.cancel(RESERVATION_ID, STRANGER, CLIENT));
                verify(reservationRepository, never()).cancelIfPending(any(), any(), any());
                verify(reservationSeatRepository, never()).deleteByReservationId(any());
        }

        @Test
        void cancelOfATerminalReservationReportsInvalidStateAndReleasesNothing() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(pendingReservation(2)));
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationRepository.cancelIfPending(eq(RESERVATION_ID), any(), any())).thenReturn(0);

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> reservationService.cancel(RESERVATION_ID, CUSTOMER, CLIENT))
                                .satisfies(ex -> assertThat(ex.errorCode())
                                                .isEqualTo(ErrorCode.RESERVATION_INVALID_STATE));
                verify(reservationSeatRepository, never()).deleteByReservationId(any());
                verifyNoInteractions(auditService);
                verify(metrics).reservation(ReservationOutcome.INVALID_STATE);
        }

        @Test
        void getByIdIsReadableByTheHolderAndAdminsOnly() {
                when(reservationRepository.findById(RESERVATION_ID)).thenReturn(Optional.of(PENDING_RESERVATION));
                when(reservationSeatRepository.findSeatNosByReservationId(RESERVATION_ID))
                                .thenReturn(List.of("A1", "A2"));

                assertThat(reservationService.getById(RESERVATION_ID, CUSTOMER).id()).isEqualTo(RESERVATION_ID);
                assertThat(reservationService.getById(RESERVATION_ID, ADMIN).seatNumbers()).containsExactly("A1", "A2");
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
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationRepository.findByEventId(eq(EVENT_ID), any()))
                                .thenReturn(new PageImpl<>(List.of(reservation)));
                when(reservationSeatRepository.findByReservationIdIn(List.of(RESERVATION_ID)))
                                .thenReturn(List.of(ReservationSeat.of(RESERVATION_ID, EVENT_ID, "A1"),
                                                ReservationSeat.of(RESERVATION_ID, EVENT_ID, "A2")));
                PageRequest pageable = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"));

                PageResponse<ReservationResponse> page = reservationService.listByEvent(EVENT_ID, null, pageable,
                                OWNER);

                assertThat(page.content()).hasSize(1);
                assertThat(page.content().getFirst().id()).isEqualTo(RESERVATION_ID);
                assertThat(page.content().getFirst().seatNumbers()).containsExactly("A1", "A2");
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> reservationService.listByEvent(EVENT_ID, null, pageable, CUSTOMER));
        }

        @Test
        void listByEventFiltersByStatusWhenAsked() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));
                when(reservationRepository.findByEventIdAndStatus(eq(EVENT_ID), eq(ReservationStatus.PENDING), any()))
                                .thenReturn(new PageImpl<>(List.of(pendingReservation(2))));
                when(reservationSeatRepository.findByReservationIdIn(any())).thenReturn(List.of());

                PageResponse<ReservationResponse> page = reservationService.listByEvent(EVENT_ID,
                                ReservationStatus.PENDING,
                                PageRequest.of(0, 20, Sort.by("createdAt")), OWNER);

                assertThat(page.content()).hasSize(1);
                verify(reservationRepository, never()).findByEventId(any(), any());
        }

        @Test
        void listByEventRejectsUnsupportedSortProperties() {
                when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(publishedEvent()));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> reservationService.listByEvent(EVENT_ID, null,
                                                PageRequest.of(0, 20, Sort.by("expiresAt")), OWNER))
                                .withMessageContaining("expiresAt");
        }

        @Test
        void expireOverdueReservationsReleasesTheSeatsAndAudits() {
                Reservation overdue = pendingReservation(2);
                when(reservationRepository.findByStatusAndExpiresAtBefore(ReservationStatus.PENDING, NOW))
                                .thenReturn(List.of(overdue));
                when(reservationRepository.cancelIfExpired(RESERVATION_ID, ReservationStatus.PENDING,
                                ReservationStatus.CANCELLED, NOW)).thenReturn(1);

                int expired = reservationService.expireOverdueReservations();

                assertThat(expired).isEqualTo(1);
                verify(reservationSeatRepository).deleteByReservationId(RESERVATION_ID);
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
                verify(reservationSeatRepository, never()).deleteByReservationId(any());
                verifyNoInteractions(auditService);
        }

        private ReservationResponse createAs(ActorContext actor, List<String> seatNumbers) {
                when(idempotencyService.start(ENDPOINT, KEY, actor.userId(), REQUEST_HASH)).thenReturn(key());
                return reservationService.createPending(EVENT_ID, new ReservationRequest(seatNumbers), actor, CLIENT,
                                ENDPOINT, KEY, REQUEST_HASH);
        }

        @SuppressWarnings("unchecked")
        private List<ReservationSeat> capturedSeats() {
                ArgumentCaptor<List<ReservationSeat>> captor = ArgumentCaptor.forClass(List.class);
                verify(reservationSeatRepository).saveAllAndFlush(captor.capture());
                return captor.getValue();
        }

        private static IdempotencyKey key() {
                return IdempotencyKey.inProgress(KEY, ENDPOINT, CUSTOMER_ID, REQUEST_HASH, NOW,
                                NOW.plus(Duration.ofHours(24)));
        }

        private static Event publishedEvent() {
                Event event = Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT, GRID, NOW);
                event.publish(NOW);
                return event;
        }

        private static Reservation pendingReservation(int seats) {
                return seats == 2 ? PENDING_RESERVATION
                                : Reservation.hold(EVENT_ID, CUSTOMER_ID, seats, NOW, NOW.plus(PENDING_TTL));
        }

}
