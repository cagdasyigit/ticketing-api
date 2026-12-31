package com.example.ticketing.controller;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.ticketing.config.OpenApiConfig;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.EventRequest;
import com.example.ticketing.dto.EventResponse;
import com.example.ticketing.dto.ManagedEventResponse;
import com.example.ticketing.dto.PageResponse;
import com.example.ticketing.dto.SeatMapResponse;
import com.example.ticketing.security.ActorContext;
import com.example.ticketing.service.EventService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springdoc.core.annotations.ParameterObject;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/events")
@Tag(name = "Events", description = "Create, publish and discover events; published content only changes through publish")
public class EventController {

    private final EventService eventService;

    public EventController(EventService eventService) {
        this.eventService = eventService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ORGANIZER','ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
    @Operation(summary = "Create a draft event", description = "ORGANIZER or ADMIN; 201 with Location: /api/events/{id}")
    public ResponseEntity<ManagedEventResponse> create(@Valid @RequestBody EventRequest request,
            @AuthenticationPrincipal @Nullable Jwt jwt, HttpServletRequest httpRequest) {
        ManagedEventResponse created = eventService.create(request, ActorContext.of(jwt),
                ClientRequestContext.from(httpRequest));
        return ResponseEntity.created(URI.create("/api/events/" + created.id())).body(created);
    }

    /**
     * Uniform view for everyone; unpublished events answer 404 unless you are
     * owner/admin.
     */
    @GetMapping("/{id}")
    @Operation(summary = "Event detail", description = "Public for published events; unpublished events are 404 unless you own them or are an ADMIN (drafts are never exposed here)")
    public EventResponse getById(@PathVariable UUID id, @AuthenticationPrincipal @Nullable Jwt jwt) {
        return eventService.getById(id, ActorContext.of(jwt));
    }

    /**
     * Seat map: the grid plus every seat's status. Same visibility rule as the
     * event detail; {@code row} narrows the listing to one row.
     */
    @GetMapping("/{id}/seats")
    @Operation(summary = "Seat map", description = "Public for published events. Every seat with status AVAILABLE, HELD or CONFIRMED; optional row=A narrows the listing to one row")
    public SeatMapResponse seatMap(@PathVariable UUID id, @RequestParam(required = false) @Nullable String row,
            @AuthenticationPrincipal @Nullable Jwt jwt) {
        return eventService.seatMap(id, row, ActorContext.of(jwt));
    }

    @PutMapping("/{id}")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
    @Operation(summary = "Replace event content", description = "Unpublished: edits in place. Published: writes a single pending draft (see pendingDraft) and leaves the live content alone")
    public ManagedEventResponse update(@PathVariable UUID id, @Valid @RequestBody EventRequest request,
            @AuthenticationPrincipal @Nullable Jwt jwt, HttpServletRequest httpRequest) {
        return eventService.update(id, request, ActorContext.of(jwt), ClientRequestContext.from(httpRequest));
    }

    @PostMapping("/{id}/publish")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
    @Operation(summary = "Publish the event or apply its pending draft", description = "Rejected when the event already started, or when the draft's seat map drops a seat that is still held (409 SEAT_LAYOUT_CONFLICT)")
    public ManagedEventResponse publish(@PathVariable UUID id, @AuthenticationPrincipal @Nullable Jwt jwt,
            HttpServletRequest httpRequest) {
        return eventService.publish(id, ActorContext.of(jwt), ClientRequestContext.from(httpRequest));
    }

    /** Management list: organisers see their own events, admins see everything. */
    @GetMapping
    @PreAuthorize("hasAnyRole('ORGANIZER','ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
    @Operation(summary = "Management list", description = "ORGANIZER sees only their own events (another ownerId is a 403); ADMIN sees all. Filters: ownerId, published, q, from, to")
    public PageResponse<ManagedEventResponse> list(@RequestParam(required = false) @Nullable UUID ownerId,
            @RequestParam(required = false) @Nullable Boolean published,
            @RequestParam(required = false) @Nullable String q,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant to,
            @ParameterObject @PageableDefault(size = 20, sort = "updatedAt", direction = Sort.Direction.DESC) Pageable pageable,
            @AuthenticationPrincipal @Nullable Jwt jwt) {
        return eventService.list(ownerId, published, q, from, to, pageable, ActorContext.of(jwt));
    }

    /** Public discovery: published events only, no token required. */
    @GetMapping("/public")
    @Operation(summary = "Public discovery", description = "Published events only, no token required. Filters: from, to (inclusive window on startsAt), q (title or venue)")
    public PageResponse<EventResponse> searchPublic(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant to,
            @RequestParam(required = false) @Nullable String q,
            @ParameterObject @PageableDefault(size = 20, sort = "startsAt", direction = Sort.Direction.ASC) Pageable pageable) {
        return eventService.searchPublic(from, to, q, pageable);
    }

}
