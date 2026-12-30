package com.example.ticketing.exception;

/**
 * Internal signal: an Idempotency-Key row already exists for this (user,
 * endpoint, key)
 * scope, so this request is a duplicate of one that already completed (or is
 * still in
 * flight). Never mapped to a response directly — the booking orchestrator
 * catches it
 * outside the transaction and replays the stored response instead.
 */
public class DuplicateIdempotencyKeyException extends RuntimeException {

    public DuplicateIdempotencyKeyException() {
        super("Idempotency key already exists");
    }

}
