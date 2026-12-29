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

import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.EventRequest;
import com.example.ticketing.dto.EventResponse;
import com.example.ticketing.dto.ManagedEventResponse;
import com.example.ticketing.dto.PageResponse;
import com.example.ticketing.security.ActorContext;
import com.example.ticketing.service.EventService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/events")
public class EventController {

    private final EventService eventService;

    public EventController(EventService eventService) {
        this.eventService = eventService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ORGANIZER','ADMIN')")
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
    public EventResponse getById(@PathVariable UUID id, @AuthenticationPrincipal @Nullable Jwt jwt) {
        return eventService.getById(id, ActorContext.of(jwt));
    }

    @PutMapping("/{id}")
    public ManagedEventResponse update(@PathVariable UUID id, @Valid @RequestBody EventRequest request,
            @AuthenticationPrincipal @Nullable Jwt jwt, HttpServletRequest httpRequest) {
        return eventService.update(id, request, ActorContext.of(jwt), ClientRequestContext.from(httpRequest));
    }

    @PostMapping("/{id}/publish")
    public ManagedEventResponse publish(@PathVariable UUID id, @AuthenticationPrincipal @Nullable Jwt jwt,
            HttpServletRequest httpRequest) {
        return eventService.publish(id, ActorContext.of(jwt), ClientRequestContext.from(httpRequest));
    }

    /** Management list: organisers see their own events, admins see everything. */
    @GetMapping
    @PreAuthorize("hasAnyRole('ORGANIZER','ADMIN')")
    public PageResponse<ManagedEventResponse> list(@RequestParam(required = false) @Nullable UUID ownerId,
            @RequestParam(required = false) @Nullable Boolean published,
            @RequestParam(required = false) @Nullable String q,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant to,
            @PageableDefault(size = 20, sort = "updatedAt", direction = Sort.Direction.DESC) Pageable pageable,
            @AuthenticationPrincipal @Nullable Jwt jwt) {
        return eventService.list(ownerId, published, q, from, to, pageable, ActorContext.of(jwt));
    }

    /** Public discovery: published events only, no token required. */
    @GetMapping("/public")
    public PageResponse<EventResponse> searchPublic(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) @Nullable Instant to,
            @RequestParam(required = false) @Nullable String q,
            @PageableDefault(size = 20, sort = "startsAt", direction = Sort.Direction.ASC) Pageable pageable) {
        return eventService.searchPublic(from, to, q, pageable);
    }

}
