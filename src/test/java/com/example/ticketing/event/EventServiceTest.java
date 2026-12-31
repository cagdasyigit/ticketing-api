package com.example.ticketing.event;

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
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.ReservationProperties;
import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.EventDraft;
import com.example.ticketing.enums.Role;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.EventRequest;
import com.example.ticketing.dto.EventResponse;
import com.example.ticketing.dto.ManagedEventResponse;
import com.example.ticketing.dto.PageResponse;
import com.example.ticketing.dto.SeatMapRequest;
import com.example.ticketing.dto.SeatMapResponse;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ResourceNotFoundException;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.ReservationSeatRepository;
import com.example.ticketing.repository.SeatStatus;
import com.example.ticketing.enums.ReservationStatus;
import com.example.ticketing.seats.SeatMap;
import com.example.ticketing.security.ActorContext;
import com.example.ticketing.service.EventService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EventServiceTest {

        private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

        private static final Instant STARTS_AT = NOW.plus(Duration.ofDays(10));

        private static final Instant ENDS_AT = STARTS_AT.plus(Duration.ofHours(3));

        private static final UUID OWNER_ID = UUID.randomUUID();

        private static final UUID OTHER_ID = UUID.randomUUID();

        private static final ClientRequestContext CLIENT = new ClientRequestContext("127.0.0.1", "test-agent");

        private static final ActorContext OWNER = new ActorContext(OWNER_ID, Set.of(Role.ORGANIZER));

        private static final ActorContext OTHER_ORGANIZER = new ActorContext(OTHER_ID, Set.of(Role.ORGANIZER));

        private static final ActorContext ADMIN = new ActorContext(UUID.randomUUID(), Set.of(Role.ADMIN));

        private static final ActorContext ANONYMOUS = new ActorContext(null, Set.of());

        @Mock
        private EventRepository eventRepository;

        @Mock
        private EventDraftRepository eventDraftRepository;

        @Mock
        private ReservationSeatRepository reservationSeatRepository;

        @Mock
        private AuditService auditService;

        private EventService eventService;

        @BeforeEach
        void setUp() {
                eventService = new EventService(eventRepository, eventDraftRepository, reservationSeatRepository,
                                auditService, new ReservationProperties(), Clock.fixed(NOW, ZoneOffset.UTC));
        }

        @Test
        void createStoresAnUnpublishedEventOwnedByTheCaller() {
                ManagedEventResponse response = eventService.create(request("Concert", 100), OWNER, CLIENT);

                assertThat(response.ownerId()).isEqualTo(OWNER_ID);
                assertThat(response.title()).isEqualTo("Concert");
                assertThat(response.published()).isFalse();
                assertThat(response.pendingDraft()).isNull();
                assertThat(response.version()).isZero();
                assertThat(response.createdAt()).isEqualTo(NOW);
                assertThat(response.updatedAt()).isEqualTo(NOW);
                assertThat(response.publishedAt()).isNull();
                verify(auditService).record(OWNER_ID, AuditAction.EVENT_CREATED, "EVENT", response.id().toString(),
                                CLIENT);
        }

        @Test
        void createRejectsEventsThatStartInThePast() {
                EventRequest past = new EventRequest("Concert", "Hall", NOW.minusSeconds(1),
                                NOW.plusSeconds(3600), new SeatMapRequest(List.of("A"), 100));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.create(past, OWNER, CLIENT))
                                .withMessageContaining("startsAt");
                verifyNoInteractions(eventRepository, auditService);
        }

        @Test
        void createRejectsInvertedTimeRangeAndAnInvalidSeatMap() {
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.create(
                                                new EventRequest("Concert", "Hall", STARTS_AT, STARTS_AT,
                                                                new SeatMapRequest(List.of("A"), 1)),
                                                OWNER, CLIENT))
                                .withMessageContaining("endsAt");
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.create(
                                                new EventRequest("Concert", "Hall", STARTS_AT, ENDS_AT,
                                                                new SeatMapRequest(List.of("A"), 0)),
                                                OWNER, CLIENT))
                                .withMessageContaining("seatsPerRow");
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.create(
                                                new EventRequest("Concert", "Hall", STARTS_AT, ENDS_AT,
                                                                new SeatMapRequest(List.of("A", "A"), 5)),
                                                OWNER, CLIENT))
                                .withMessageContaining("more than once");
        }

        @Test
        void createWithoutASeatMapUsesTheConfiguredDefaultGrid() {
                EventRequest noSeatMap = new EventRequest("Concert", "Hall", STARTS_AT, ENDS_AT, null);

                ManagedEventResponse response = eventService.create(noSeatMap, OWNER, CLIENT);

                // ReservationProperties default: rows A-G x 30 seats.
                assertThat(response.seatMap().rows()).containsExactly("A", "B", "C", "D", "E", "F", "G");
                assertThat(response.seatMap().seatsPerRow()).isEqualTo(30);
                assertThat(response.capacity()).isEqualTo(210);
        }

        @Test
        void createRequiresAnAuthenticatedActor() {
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> eventService.create(request("Concert", 1), ANONYMOUS, CLIENT));
        }

        @Test
        void getByIdHidesUnpublishedEventsFromEveryoneButOwnerAndAdmin() {
                Event event = unpublishedEvent();
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));

                assertThat(eventService.getById(event.getId(), OWNER).title()).isEqualTo("Concert");
                assertThat(eventService.getById(event.getId(), ADMIN).title()).isEqualTo("Concert");
                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> eventService.getById(event.getId(), OTHER_ORGANIZER))
                                .extracting(ex -> ((ResourceNotFoundException) ex).errorCode())
                                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);
                assertThatExceptionOfType(ResourceNotFoundException.class)
                                .isThrownBy(() -> eventService.getById(event.getId(), ANONYMOUS));
        }

        @Test
        void getByIdShowsPublishedEventsToAnyone() {
                Event event = publishedEvent();
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));

                assertThat(eventService.getById(event.getId(), ANONYMOUS).published()).isTrue();
        }

        @Test
        void updatingAForeignEventIsDenied() {
                Event event = unpublishedEvent();
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));

                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> eventService.update(event.getId(), request("Hijack", 1),
                                                OTHER_ORGANIZER, CLIENT));

                assertThat(event.getTitle()).isEqualTo("Concert");
                verifyNoInteractions(eventDraftRepository, auditService);
        }

        @Test
        void updatingAnUnpublishedEventMutatesTheLiveRow() {
                Event event = Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT, grid(100),
                                NOW.minus(Duration.ofHours(2)));
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));

                ManagedEventResponse response = eventService.update(event.getId(), request("New title", 50), OWNER,
                                CLIENT);

                assertThat(response.title()).isEqualTo("New title");
                assertThat(response.capacity()).isEqualTo(50);
                assertThat(response.pendingDraft()).isNull();
                assertThat(response.updatedAt()).isEqualTo(NOW).isNotEqualTo(response.createdAt());
                verify(eventDraftRepository, never()).save(any());
                verify(eventDraftRepository, never()).saveAndFlush(any());
                verify(auditService).record(OWNER_ID, AuditAction.EVENT_UPDATED, "EVENT", event.getId().toString(),
                                CLIENT);
        }

        @Test
        void updatingAPublishedEventCreatesAPendingDraftAndLeavesTheLiveRowUntouched() {
                Event event = publishedEvent();
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));
                when(eventDraftRepository.findByEventId(event.getId())).thenReturn(Optional.empty());

                ManagedEventResponse response = eventService.update(event.getId(), request("Revised", 80), OWNER,
                                CLIENT);

                // Live content is what the public sees: it must not change.
                assertThat(response.title()).isEqualTo("Concert");
                assertThat(response.updatedAt()).isEqualTo(event.getCreatedAt().plus(Duration.ofHours(1)));
                assertThat(event.getTitle()).isEqualTo("Concert");
                assertThat(response.pendingDraft()).isNotNull();
                assertThat(response.pendingDraft().title()).isEqualTo("Revised");
                assertThat(response.pendingDraft().capacity()).isEqualTo(80);
                assertThat(response.pendingDraft().updatedAt()).isEqualTo(NOW);
                verify(eventDraftRepository).saveAndFlush(any(EventDraft.class));
        }

        @Test
        void updatingAPublishedEventWithAnOpenDraftEditsThatDraftInPlace() {
                Event event = publishedEvent();
                EventDraft existing = EventDraft.of(event.getId(), "Earlier draft", "Hall", STARTS_AT, ENDS_AT,
                                grid(100), NOW.minus(Duration.ofMinutes(30)));
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));
                when(eventDraftRepository.findByEventId(event.getId())).thenReturn(Optional.of(existing));

                ManagedEventResponse response = eventService.update(event.getId(), request("Revised twice", 60), OWNER,
                                CLIENT);

                assertThat(existing.getTitle()).isEqualTo("Revised twice");
                assertThat(response.pendingDraft().id()).isEqualTo(existing.getId());
                assertThat(response.pendingDraft().title()).isEqualTo("Revised twice");
                verify(eventDraftRepository).saveAndFlush(existing);
                verify(eventDraftRepository, never()).save(any());
        }

        @Test
        void publishingAnUnpublishedEventMarksItLive() {
                Event event = unpublishedEvent();
                when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));

                ManagedEventResponse response = eventService.publish(event.getId(), OWNER, CLIENT);

                assertThat(response.published()).isTrue();
                assertThat(response.publishedAt()).isEqualTo(NOW);
                assertThat(response.updatedAt()).isEqualTo(NOW);
                assertThat(response.pendingDraft()).isNull();
                verify(eventDraftRepository, never()).findByEventId(any());
                verify(auditService).record(OWNER_ID, AuditAction.EVENT_PUBLISHED, "EVENT", event.getId().toString(),
                                CLIENT);
        }

        @Test
        void publishingAPendingDraftSwitchesTheLiveContentAndRemovesTheDraft() {
                Event event = publishedEvent();
                EventDraft draft = EventDraft.of(event.getId(), "Revised", "New Hall",
                                STARTS_AT.plus(Duration.ofDays(1)),
                                ENDS_AT.plus(Duration.ofDays(1)), new SeatMap(List.of("A"), 250),
                                NOW.minus(Duration.ofMinutes(10)));
                when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));
                when(eventDraftRepository.findByEventId(event.getId())).thenReturn(Optional.of(draft));

                ManagedEventResponse response = eventService.publish(event.getId(), OWNER, CLIENT);

                assertThat(event.getTitle()).isEqualTo("Revised");
                assertThat(event.getVenue()).isEqualTo("New Hall");
                assertThat(event.getCapacity()).isEqualTo(250);
                assertThat(response.title()).isEqualTo("Revised");
                assertThat(response.pendingDraft()).isNull();
                assertThat(response.publishedAt()).isEqualTo(NOW);
                verify(eventDraftRepository).delete(draft);
        }

        @Test
        void publishingAnAlreadyPublishedEventWithoutADraftConflicts() {
                Event event = publishedEvent();
                when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));
                when(eventDraftRepository.findByEventId(event.getId())).thenReturn(Optional.empty());

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> eventService.publish(event.getId(), OWNER, CLIENT))
                                .extracting(ex -> ((ConflictException) ex).errorCode())
                                .isEqualTo(ErrorCode.EVENT_ALREADY_PUBLISHED);
                verifyNoInteractions(auditService);
        }

        @Test
        void publishingRejectsAnEventWhoseStartHasPassed() {
                Event event = Event.draft(OWNER_ID, "Old", "Hall", NOW.minus(Duration.ofHours(2)),
                                NOW.minus(Duration.ofHours(1)), grid(10), NOW.minus(Duration.ofDays(5)));
                when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.publish(event.getId(), OWNER, CLIENT))
                                .withMessageContaining("start time");
                assertThat(event.isPublished()).isFalse();
        }

        @Test
        void publishingAForeignEventIsDenied() {
                Event event = unpublishedEvent();
                when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));

                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> eventService.publish(event.getId(), OTHER_ORGANIZER, CLIENT));
        }

        @Test
        void anOrganizerCannotListAnotherOwnersEvents() {
                assertThatExceptionOfType(AccessDeniedException.class)
                                .isThrownBy(() -> eventService.list(OTHER_ID, null, null, null, null,
                                                PageRequest.of(0, 20), OWNER));
                verifyNoInteractions(eventRepository, eventDraftRepository);
        }

        @Test
        void listingAttachesPendingDraftsToThePage() {
                Event event = publishedEvent();
                EventDraft draft = EventDraft.of(event.getId(), "Revised", "Hall", STARTS_AT, ENDS_AT, grid(100),
                                NOW);
                PageRequest pageable = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "updatedAt"));
                when(eventRepository.findAll(ArgumentMatchers.<Specification<Event>>any(), eq(pageable)))
                                .thenReturn(new PageImpl<>(List.of(event), pageable, 1));
                when(eventDraftRepository.findByEventIdIn(List.of(event.getId()))).thenReturn(List.of(draft));

                PageResponse<ManagedEventResponse> response = eventService.list(null, null, null, null, null, pageable,
                                OWNER);

                assertThat(response.totalElements()).isEqualTo(1);
                assertThat(response.content()).hasSize(1);
                assertThat(response.content().get(0).pendingDraft()).isNotNull();
                assertThat(response.content().get(0).pendingDraft().title()).isEqualTo("Revised");
        }

        @Test
        void listingWithoutDraftsSkipsTheDraftQuery() {
                Event event = unpublishedEvent();
                Pageable pageable = PageRequest.of(0, 20);
                when(eventRepository.findAll(ArgumentMatchers.<Specification<Event>>any(), eq(pageable)))
                                .thenReturn(new PageImpl<>(List.of(event), pageable, 1));

                PageResponse<ManagedEventResponse> response = eventService.list(null, null, null, null, null, pageable,
                                OWNER);

                assertThat(response.content().get(0).pendingDraft()).isNull();
                verifyNoInteractions(eventDraftRepository);
        }

        @Test
        void publicSearchRejectsAnInvertedWindow() {
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.searchPublic(NOW, NOW.minusSeconds(1), null,
                                                PageRequest.of(0, 20)))
                                .withMessageContaining("from");
                verifyNoInteractions(eventRepository);
        }

        @Test
        void searchesRejectUnknownSortProperties() {
                PageRequest byOwner = PageRequest.of(0, 20, Sort.by("ownerId"));

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.searchPublic(null, null, null, byOwner))
                                .withMessageContaining("Unsupported sort property: ownerId");
                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.list(null, null, null, null, null, byOwner, OWNER));
        }

        @Test
        void publicSearchMapsEventsToTheUniformView() {
                Event event = publishedEvent();
                Pageable pageable = PageRequest.of(0, 20, Sort.by("startsAt"));
                when(eventRepository.findAll(ArgumentMatchers.<Specification<Event>>any(), eq(pageable)))
                                .thenReturn(new PageImpl<>(List.of(event), pageable, 1));

                PageResponse<EventResponse> response = eventService.searchPublic(null, null, "con", pageable);

                assertThat(response.content()).hasSize(1);
                assertThat(response.content().get(0).title()).isEqualTo("Concert");
                assertThat(response.content().get(0).published()).isTrue();
                verifyNoInteractions(eventDraftRepository);
        }

        @Test
        void publishingRejectsADraftThatDropsASeatWhichIsStillHeld() {
                Event event = publishedEvent();
                EventDraft draft = EventDraft.of(event.getId(), "Revised", "Hall", STARTS_AT, ENDS_AT, grid(4), NOW);
                when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));
                when(eventDraftRepository.findByEventId(event.getId())).thenReturn(Optional.of(draft));
                when(reservationSeatRepository.findSeatNosByEventId(event.getId()))
                                .thenReturn(List.of("A1", "A7"));

                assertThatExceptionOfType(ConflictException.class)
                                .isThrownBy(() -> eventService.publish(event.getId(), OWNER, CLIENT))
                                .satisfies(ex -> {
                                        assertThat(ex.errorCode()).isEqualTo(ErrorCode.SEAT_LAYOUT_CONFLICT);
                                        assertThat(ex.getMessage()).contains("A7").doesNotContain("A1,");
                                });
                assertThat(event.getCapacity()).isEqualTo(100);
                verify(eventDraftRepository, never()).delete(any());
                verifyNoInteractions(auditService);
        }

        @Test
        void seatMapListsEverySeatWithTheStatusOfItsReservation() {
                Event event = Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT,
                                new SeatMap(List.of("A", "B"), 2), NOW.minus(Duration.ofHours(2)));
                event.publish(NOW.minus(Duration.ofHours(1)));
                when(eventRepository.findById(event.getId())).thenReturn(Optional.of(event));
                when(reservationSeatRepository.findSeatStatuses(event.getId()))
                                .thenReturn(List.of(new SeatStatus("A1", ReservationStatus.CONFIRMED),
                                                new SeatStatus("B2", ReservationStatus.PENDING)));

                SeatMapResponse map = eventService.seatMap(event.getId(), null, ANONYMOUS);

                assertThat(map.rows()).containsExactly("A", "B");
                assertThat(map.seatsPerRow()).isEqualTo(2);
                assertThat(map.capacity()).isEqualTo(4);
                assertThat(map.seatsAvailable()).isEqualTo(2);
                assertThat(map.seats()).extracting(seat -> seat.seatNo() + "=" + seat.status())
                                .containsExactly("A1=CONFIRMED", "A2=AVAILABLE", "B1=AVAILABLE", "B2=HELD");

                SeatMapResponse rowB = eventService.seatMap(event.getId(), "b", ANONYMOUS);
                assertThat(rowB.seats()).extracting(seat -> seat.seatNo()).containsExactly("B1", "B2");
                assertThat(rowB.seatsAvailable()).isEqualTo(2);

                assertThatExceptionOfType(BadRequestException.class)
                                .isThrownBy(() -> eventService.seatMap(event.getId(), "Z", ANONYMOUS))
                                .withMessageContaining("Unknown seat row");
        }

        private static EventRequest request(String title, int seatsInRow) {
                return new EventRequest(title, "Hall", STARTS_AT, ENDS_AT,
                                new SeatMapRequest(List.of("A"), seatsInRow));
        }

        private static SeatMap grid(int seatsInRow) {
                return new SeatMap(List.of("A"), seatsInRow);
        }

        private static Event unpublishedEvent() {
                return Event.draft(OWNER_ID, "Concert", "Hall", STARTS_AT, ENDS_AT, grid(100),
                                NOW.minus(Duration.ofHours(2)));
        }

        private static Event publishedEvent() {
                Event event = unpublishedEvent();
                event.publish(NOW.minus(Duration.ofHours(1)));
                return event;
        }

}
