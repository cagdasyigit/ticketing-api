package com.example.ticketing.exception;

import java.util.Locale;

import org.springframework.http.HttpStatus;

/**
 * Stable, machine-readable error catalogue. {@code code} is the contract
 * clients switch on;
 * the HTTP status and title are derived from it so a code can never drift from
 * its status.
 */
public enum ErrorCode {

	VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Request validation failed"),
	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Invalid request"),
	IDEMPOTENCY_KEY_REQUIRED(HttpStatus.BAD_REQUEST, "Idempotency-Key header is required"),

	UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "Authentication is required"),
	INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid email or password"),
	INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Invalid or expired refresh token"),

	ACCESS_DENIED(HttpStatus.FORBIDDEN, "Access denied"),

	USER_NOT_FOUND(HttpStatus.NOT_FOUND, "User not found"),
	EVENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Event not found"),
	RESERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "Reservation not found"),

	EMAIL_ALREADY_REGISTERED(HttpStatus.CONFLICT, "Email is already registered"),
	EVENT_ALREADY_PUBLISHED(HttpStatus.CONFLICT, "Event is already published"),
	CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "Concurrent modification"),
	IDEMPOTENCY_KEY_REUSED(HttpStatus.CONFLICT, "Idempotency-Key was already used with a different request"),
	IDEMPOTENCY_IN_PROGRESS(HttpStatus.CONFLICT, "A request with this Idempotency-Key is still in progress"),
	EVENT_NOT_PUBLISHED(HttpStatus.CONFLICT, "Event is not published"),
	EVENT_ALREADY_STARTED(HttpStatus.CONFLICT, "Event has already started"),
	INSUFFICIENT_SEATS(HttpStatus.CONFLICT, "Not enough seats available"),
	RESERVATION_INVALID_STATE(HttpStatus.CONFLICT, "Reservation is not in a valid state for this operation"),
	RESERVATION_EXPIRED(HttpStatus.CONFLICT, "Reservation has expired"),
	EVENT_CAPACITY_BELOW_RESERVATIONS(HttpStatus.CONFLICT, "Capacity cannot be lower than reserved seats"),

	RATE_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),

	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error");

	private static final String TYPE_BASE = "https://api.ticketing.example/problems/";

	private final HttpStatus status;

	private final String title;

	ErrorCode(HttpStatus status, String title) {
		this.status = status;
		this.title = title;
	}

	public HttpStatus status() {
		return status;
	}

	public String title() {
		return title;
	}

	/** Absolute, stable URI used as the RFC 9457 {@code type} member. */
	public String type() {
		return TYPE_BASE + name().toLowerCase(Locale.ROOT).replace('_', '-');
	}

}
