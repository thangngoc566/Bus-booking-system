package com.example.busbooking.domain.exception;

/**
 * Thrown when a client reuses an {@code Idempotency-Key} with different booking parameters.
 */
public class IdempotencyConflictException extends RuntimeException {
    public IdempotencyConflictException(String message) {
        super(message);
    }
}
