package com.example.ticketing.controller;

import java.net.URI;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.ticketing.config.OpenApiConfig;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.PageResponse;
import com.example.ticketing.dto.ReservationRequest;
import com.example.ticketing.dto.ReservationResponse;
import com.example.ticketing.enums.ReservationStatus;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.security.ActorContext;
import com.example.ticketing.service.ReservationBookingService;
import com.example.ticketing.service.ReservationBookingService.BookingOutcome;
import com.example.ticketing.service.ReservationService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springdoc.core.annotations.ParameterObject;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * Reservation endpoints. Booking is the one endpoint that requires an
 * Idempotency-Key
 * header: a retry with the same key and body returns the original response
 * (marked with
 * {@code Idempotency-Replayed: true}) instead of holding a second set of seats.
 */
@RestController
@RequestMapping("/api")
@Tag(name = "Reservations", description = "Hold, confirm and cancel seats; booking is idempotent via the Idempotency-Key header")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class ReservationController {

    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private static final String IDEMPOTENCY_REPLAYED_HEADER = "Idempotency-Replayed";

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;

    private final ReservationBookingService bookingService;

    private final ReservationService reservationService;

    public ReservationController(ReservationBookingService bookingService, ReservationService reservationService) {
        this.bookingService = bookingService;
        this.reservationService = reservationService;
    }

    @PostMapping("/events/{eventId}/reservations")
    @Operation(summary = "Hold seats", description = "Any authenticated user. Required header: Idempotency-Key (same key + same body replays; same key + different body is 409 IDEMPOTENCY_KEY_REUSED). 201 with Location: /api/reservations/{id}; 409 SEAT_UNAVAILABLE with unavailableSeats when a requested seat is already held")
    public ResponseEntity<ReservationResponse> create(@PathVariable UUID eventId,
            @Valid @RequestBody ReservationRequest request,
            @Parameter(description = "Client-generated key, unique per user and endpoint, at most 255 characters", required = true, example = "6f2f2ad3-booking-1", schema = @Schema(type = "string")) @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) @Nullable String idempotencyKey,
            @AuthenticationPrincipal @Nullable Jwt jwt, HttpServletRequest httpRequest) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BadRequestException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, "Idempotency-Key header is required");
        }
        if (idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new BadRequestException("Idempotency-Key must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH
                    + " characters");
        }

        String endpoint = "POST " + httpRequest.getRequestURI();
        BookingOutcome outcome = bookingService.book(eventId, request, ActorContext.of(jwt),
                ClientRequestContext.from(httpRequest), endpoint, idempotencyKey);

        return switch (outcome) {
            case BookingOutcome.Created created -> {
                ReservationResponse body = created.response();
                yield ResponseEntity.created(URI.create("/api/reservations/" + body.id())).body(body);
            }
            case BookingOutcome.Replayed replayed -> ResponseEntity.status(replayed.status())
                    .header(IDEMPOTENCY_REPLAYED_HEADER, "true")
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(replayed.response());
        };
    }

    @GetMapping("/reservations/{reservationId}")
    @Operation(summary = "Reservation detail", description = "Readable by the holder and by ADMINs")
    public ReservationResponse get(@PathVariable UUID reservationId, @AuthenticationPrincipal @Nullable Jwt jwt) {
        return reservationService.getById(reservationId, ActorContext.of(jwt));
    }

    @PostMapping("/reservations/{reservationId}/confirm")
    @Operation(summary = "Confirm a hold", description = "The holder or an ADMIN (the event organizer cannot confirm). PENDING to CONFIRMED, once; 409 RESERVATION_EXPIRED if the hold lapsed")
    public ReservationResponse confirm(@PathVariable UUID reservationId, @AuthenticationPrincipal @Nullable Jwt jwt,
            HttpServletRequest httpRequest) {
        return reservationService.confirm(reservationId, ActorContext.of(jwt),
                ClientRequestContext.from(httpRequest));
    }

    @PostMapping("/reservations/{reservationId}/cancel")
    @Operation(summary = "Cancel a hold", description = "The holder, the event organizer or an ADMIN. PENDING to CANCELLED and the seats go back to the event")
    public ReservationResponse cancel(@PathVariable UUID reservationId, @AuthenticationPrincipal @Nullable Jwt jwt,
            HttpServletRequest httpRequest) {
        return reservationService.cancel(reservationId, ActorContext.of(jwt), ClientRequestContext.from(httpRequest));
    }

    /** Organizer view of an event's reservations, optionally filtered by status. */
    @GetMapping("/events/{eventId}/reservations")
    @Operation(summary = "List an event's reservations", description = "The event's organizer or ADMIN; optional status filter (PENDING, CONFIRMED, CANCELLED)")
    public PageResponse<ReservationResponse> listByEvent(@PathVariable UUID eventId,
            @RequestParam(required = false) @Nullable ReservationStatus status,
            @ParameterObject @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable,
            @AuthenticationPrincipal @Nullable Jwt jwt) {
        return reservationService.listByEvent(eventId, status, pageable, ActorContext.of(jwt));
    }

}
