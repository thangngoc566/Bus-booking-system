package com.example.busbooking.domain.exception;

/**
 * Signals a concurrent unique-constraint collision on {@code (user_id, idempotency_key)}
 * so the write transaction rolls back before replaying the committed booking.
 */
public class DuplicateIdempotencyKeyException extends RuntimeException {
    public DuplicateIdempotencyKeyException(String idempotencyKey) {
        super("Duplicate idempotency key: " + idempotencyKey);
    }
}
