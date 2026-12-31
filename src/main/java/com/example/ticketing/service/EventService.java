package com.example.ticketing.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.ReservationProperties;
import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.EventDraft;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.EventRequest;
import com.example.ticketing.dto.EventResponse;
import com.example.ticketing.dto.ManagedEventResponse;
import com.example.ticketing.dto.PageResponse;
import com.example.ticketing.dto.SeatMapRequest;
import com.example.ticketing.dto.SeatMapResponse;
import com.example.ticketing.dto.SeatView;
import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.enums.ReservationStatus;
import com.example.ticketing.enums.SeatAvailability;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ResourceNotFoundException;
import com.example.ticketing.repository.EventDraftRepository;
import com.example.ticketing.repository.EventRepository;
import com.example.ticketing.repository.EventSeatCount;
import com.example.ticketing.repository.ReservationSeatRepository;
import com.example.ticketing.repository.SeatStatus;
import com.example.ticketing.repository.impl.EventSpecifications;
import com.example.ticketing.seats.SeatLabels;
import com.example.ticketing.seats.SeatMap;
import com.example.ticketing.security.ActorContext;

/**
 * Event lifecycle and queries.
 *
 * Editability follows the publication state:
 * - never published: {@code PUT} edits the live row in place;
 * - published: {@code PUT} writes a single pending {@link EventDraft}; the live
 * row (what the
 * public sees) only changes when the owner publishes again.
 *
 * Ownership is checked here rather than in SpEL: the entity has to be loaded
 * anyway, and
 * doing it here keeps the 404-before-403 ordering explicit (a foreign draft is
 * a 404, a
 * foreign event is a 403). Failures throw Spring Security's
 * {@link AccessDeniedException},
 * which the existing handler chain turns into a 403 ProblemDetail.
 */
@Service
public class EventService {

    private static final String RESOURCE_TYPE = "EVENT";

    private static final Set<String> SORTABLE_PROPERTIES = Set.of("startsAt", "capacity", "title", "createdAt",
            "updatedAt", "publishedAt");

    private final EventRepository eventRepository;

    private final EventDraftRepository eventDraftRepository;

    private final ReservationSeatRepository reservationSeatRepository;

    private final AuditService auditService;

    private final ReservationProperties properties;

    private final Clock clock;

    public EventService(EventRepository eventRepository, EventDraftRepository eventDraftRepository,
            ReservationSeatRepository reservationSeatRepository, AuditService auditService,
            ReservationProperties properties, Clock clock) {
        this.eventRepository = eventRepository;
        this.eventDraftRepository = eventDraftRepository;
        this.reservationSeatRepository = reservationSeatRepository;
        this.auditService = auditService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public ManagedEventResponse create(EventRequest request, ActorContext actor, ClientRequestContext context) {
        UUID ownerId = requireActor(actor);
        validateContent(request);
        Instant now = clock.instant();
        if (!request.startsAt().isAfter(now)) {
            throw new BadRequestException("startsAt must be in the future");
        }

        SeatMap seatMap = (request.seatMap() == null) ? properties.defaultSeatMap()
                : resolveSeatMap(request.seatMap());
        Event event = Event.draft(ownerId, request.title(), request.venue(), request.startsAt(), request.endsAt(),
                seatMap, now);
        eventRepository.save(event);
        auditService.record(ownerId, AuditAction.EVENT_CREATED, RESOURCE_TYPE, event.getId().toString(), context);
        return ManagedEventResponse.of(event, null, 0);
    }

    /**
     * Uniform view for every caller. Unpublished events are invisible (404) to
     * everybody but
     * the owner and admins, so the endpoint does not leak that a draft exists.
     */
    @Transactional(readOnly = true)
    public EventResponse getById(UUID eventId, ActorContext actor) {
        Event event = loadVisible(eventId, actor);
        return EventResponse.from(event, reservationSeatRepository.countByEventId(eventId));
    }

    /**
     * Seat map of an event: the grid with every seat's status. Same visibility rule
     * as {@link #getById}; {@code row} narrows the listing to one row while the
     * totals keep describing the whole event.
     */
    @Transactional(readOnly = true)
    public SeatMapResponse seatMap(UUID eventId, @Nullable String row, ActorContext actor) {
        Event event = loadVisible(eventId, actor);
        SeatMap seatMap = event.seatMap();
        String rowFilter = null;
        if (row != null && !row.isBlank()) {
            rowFilter = SeatLabels.normalise(row);
            if (!seatMap.rows().contains(rowFilter)) {
                throw new BadRequestException("Unknown seat row: " + row);
            }
        }
        Map<String, SeatAvailability> statuses = reservationSeatRepository.findSeatStatuses(eventId).stream()
                .collect(Collectors.toMap(SeatStatus::seatNo,
                        seat -> seat.status() == ReservationStatus.CONFIRMED ? SeatAvailability.CONFIRMED
                                : SeatAvailability.HELD));
        List<SeatView> seats = new ArrayList<>(seatMap.capacity());
        for (String rowLabel : seatMap.rows()) {
            if (rowFilter == null || rowFilter.equals(rowLabel)) {
                for (int number = 1; number <= seatMap.seatsPerRow(); number++) {
                    String seatNo = SeatLabels.seatLabel(rowLabel, number);
                    seats.add(new SeatView(seatNo, rowLabel, number,
                            statuses.getOrDefault(seatNo, SeatAvailability.AVAILABLE)));
                }
            }
        }
        return new SeatMapResponse(seatMap.rows(), seatMap.seatsPerRow(), seatMap.capacity(),
                seatMap.capacity() - statuses.size(), seats);
    }

    @Transactional
    public ManagedEventResponse update(UUID eventId, EventRequest request, ActorContext actor,
            ClientRequestContext context) {
        Event event = loadManageable(eventId, actor);
        validateContent(request);
        Instant now = clock.instant();
        // An omitted seat map keeps the event's own grid: defaulting it would silently
        // resize the seat map on every PUT.
        SeatMap seatMap = (request.seatMap() == null) ? event.seatMap() : resolveSeatMap(request.seatMap());
        long seatsTaken = reservationSeatRepository.countByEventId(eventId);

        if (!event.isPublished()) {
            event.updateContent(request.title(), request.venue(), request.startsAt(), request.endsAt(), seatMap, now);
            // Flush before mapping: the response must report the version the database now
            // holds.
            eventRepository.saveAndFlush(event);
            auditService.record(actor.userId(), AuditAction.EVENT_UPDATED, RESOURCE_TYPE, eventId.toString(),
                    context);
            return ManagedEventResponse.of(event, null, seatsTaken);
        }

        // Published: the public content is immutable until the owner publishes the
        // revision.
        EventDraft draft = eventDraftRepository.findByEventId(eventId).orElse(null);
        if (draft == null) {
            draft = EventDraft.of(eventId, request.title(), request.venue(), request.startsAt(), request.endsAt(),
                    seatMap, now);
            try {
                // Flush now so that losing the race for the single draft row (unique event_id)
                // surfaces here and becomes a retryable 409 rather than a 500 at commit time.
                eventDraftRepository.saveAndFlush(draft);
            } catch (DataIntegrityViolationException ex) {
                throw new ConflictException(ErrorCode.CONCURRENT_MODIFICATION,
                        "Concurrent edit of this event, retry the request");
            }
        } else {
            draft.updateContent(request.title(), request.venue(), request.startsAt(), request.endsAt(), seatMap,
                    now);
            eventDraftRepository.saveAndFlush(draft);
        }
        auditService.record(actor.userId(), AuditAction.EVENT_UPDATED, RESOURCE_TYPE, eventId.toString(), context);
        return ManagedEventResponse.of(event, draft, seatsTaken);
    }

    @Transactional
    public ManagedEventResponse publish(UUID eventId, ActorContext actor, ClientRequestContext context) {
        // Row lock: the layout check below must not race a concurrent publish.
        Event event = loadManageableForUpdate(eventId, actor);
        Instant now = clock.instant();

        if (!event.isPublished()) {
            event.publish(now);
            eventRepository.saveAndFlush(event);
        } else {
            EventDraft draft = eventDraftRepository.findByEventId(eventId)
                    .orElseThrow(() -> new ConflictException(ErrorCode.EVENT_ALREADY_PUBLISHED,
                            "Event is already published and has no pending draft"));
            SeatMap draftSeatMap = draft.seatMap();
            // A held seat that no longer exists in the new grid would strand its
            // reservation: refuse the publish and name the seats instead.
            List<String> orphaned = reservationSeatRepository.findSeatNosByEventId(eventId).stream()
                    .filter(seatNo -> !draftSeatMap.contains(seatNo))
                    .sorted(SeatLabels.SEAT_ORDER)
                    .toList();
            if (!orphaned.isEmpty()) {
                throw new ConflictException(ErrorCode.SEAT_LAYOUT_CONFLICT, "Seat(s) "
                        + String.join(", ", orphaned) + " are still held and do not exist in the new seat map");
            }
            event.applyDraft(draft, now);
            eventDraftRepository.delete(draft);
            // Flush before mapping so the response reports the new version and timestamp.
            eventRepository.saveAndFlush(event);
        }

        auditService.record(actor.userId(), AuditAction.EVENT_PUBLISHED, RESOURCE_TYPE, eventId.toString(),
                context);
        return ManagedEventResponse.of(event, null, reservationSeatRepository.countByEventId(eventId));
    }

    @Transactional(readOnly = true)
    public PageResponse<ManagedEventResponse> list(@Nullable UUID ownerIdFilter, @Nullable Boolean published,
            @Nullable String q, @Nullable Instant from, @Nullable Instant to, Pageable pageable, ActorContext actor) {
        UUID scopedOwnerId = resolveOwnerScope(ownerIdFilter, actor);
        validateTimeWindow(from, to);
        validateSort(pageable);

        Specification<Event> spec = (root, query, cb) -> cb.conjunction();
        if (scopedOwnerId != null) {
            spec = spec.and(EventSpecifications.ownedBy(scopedOwnerId));
        }
        if (published != null) {
            spec = spec.and(published ? EventSpecifications.published() : EventSpecifications.unpublished());
        }
        if (hasText(q)) {
            spec = spec.and(EventSpecifications.textMatches(q));
        }
        if (from != null) {
            spec = spec.and(EventSpecifications.startsAtFrom(from));
        }
        if (to != null) {
            spec = spec.and(EventSpecifications.startsAtTo(to));
        }

        Page<Event> page = eventRepository.findAll(spec, pageable);
        Map<UUID, EventDraft> drafts = loadDrafts(page.getContent());
        Map<UUID, Long> seatsTaken = loadSeatCounts(page.getContent());
        return PageResponse.from(page.map(event -> ManagedEventResponse.of(event, drafts.get(event.getId()),
                seatsTaken.getOrDefault(event.getId(), 0L))));
    }

    @Transactional(readOnly = true)
    public PageResponse<EventResponse> searchPublic(@Nullable Instant from, @Nullable Instant to, @Nullable String q,
            Pageable pageable) {
        validateTimeWindow(from, to);
        validateSort(pageable);

        Specification<Event> spec = EventSpecifications.published();
        if (hasText(q)) {
            spec = spec.and(EventSpecifications.textMatches(q));
        }
        if (from != null) {
            spec = spec.and(EventSpecifications.startsAtFrom(from));
        }
        if (to != null) {
            spec = spec.and(EventSpecifications.startsAtTo(to));
        }

        Page<Event> page = eventRepository.findAll(spec, pageable);
        Map<UUID, Long> seatsTaken = loadSeatCounts(page.getContent());
        return PageResponse.from(page.map(
                event -> EventResponse.from(event, seatsTaken.getOrDefault(event.getId(), 0L))));
    }

    private Event loadVisible(UUID eventId, ActorContext actor) {
        Event event = eventRepository.findById(eventId).orElseThrow(EventService::eventNotFound);
        if (!event.isPublished() && !actor.canManage(event.getOwnerId())) {
            throw eventNotFound();
        }
        return event;
    }

    private Event loadManageable(UUID eventId, ActorContext actor) {
        Event event = eventRepository.findById(eventId).orElseThrow(EventService::eventNotFound);
        if (!actor.canManage(event.getOwnerId())) {
            throw new AccessDeniedException("You may only manage your own events");
        }
        return event;
    }

    /**
     * Same as {@link #loadManageable} but takes a pessimistic write lock on the
     * event row.
     */
    private Event loadManageableForUpdate(UUID eventId, ActorContext actor) {
        Event event = eventRepository.findByIdForUpdate(eventId).orElseThrow(EventService::eventNotFound);
        if (!actor.canManage(event.getOwnerId())) {
            throw new AccessDeniedException("You may only manage your own events");
        }
        return event;
    }

    /**
     * ADMIN: optional free filter (null = all owners). ORGANIZER: always scoped to
     * self.
     */
    private static @Nullable UUID resolveOwnerScope(@Nullable UUID ownerIdFilter, ActorContext actor) {
        if (actor.isAdmin()) {
            return ownerIdFilter;
        }
        UUID userId = requireActor(actor);
        if (ownerIdFilter != null && !ownerIdFilter.equals(userId)) {
            throw new AccessDeniedException("You may only list your own events");
        }
        return userId;
    }

    private static UUID requireActor(ActorContext actor) {
        UUID userId = actor.userId();
        if (userId == null) {
            throw new AccessDeniedException("Authentication required");
        }
        return userId;
    }

    private Map<UUID, EventDraft> loadDrafts(List<Event> events) {
        // Only published events can have a pending revision; skip the query when there
        // are none.
        List<UUID> publishedIds = events.stream().filter(Event::isPublished).map(Event::getId).toList();
        if (publishedIds.isEmpty()) {
            return Map.of();
        }
        return eventDraftRepository.findByEventIdIn(publishedIds)
                .stream()
                .collect(Collectors.toMap(EventDraft::getEventId, Function.identity()));
    }

    /** Seats held per event, one query for the whole page. */
    private Map<UUID, Long> loadSeatCounts(List<Event> events) {
        if (events.isEmpty()) {
            return Map.of();
        }
        return reservationSeatRepository.countByEventIds(events.stream().map(Event::getId).toList())
                .stream()
                .collect(Collectors.toMap(EventSeatCount::eventId, EventSeatCount::seats));
    }

    private static SeatMap resolveSeatMap(SeatMapRequest request) {
        try {
            return SeatMap.from(request.rows(), request.seatsPerRow());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage());
        }
    }

    private static void validateContent(EventRequest request) {
        if (!request.endsAt().isAfter(request.startsAt())) {
            throw new BadRequestException("endsAt must be after startsAt");
        }
    }

    private static void validateTimeWindow(@Nullable Instant from, @Nullable Instant to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new BadRequestException("from must not be after to");
        }
    }

    private static void validateSort(Pageable pageable) {
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE_PROPERTIES.contains(order.getProperty())) {
                throw new BadRequestException("Unsupported sort property: " + order.getProperty());
            }
        }
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isBlank();
    }

    private static ResourceNotFoundException eventNotFound() {
        return new ResourceNotFoundException(ErrorCode.EVENT_NOT_FOUND, "Event not found");
    }

}
