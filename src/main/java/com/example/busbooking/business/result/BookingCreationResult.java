package com.example.busbooking.business.result;

import com.example.busbooking.domain.model.Booking;

/**
 * Result of creating a booking with optional {@code Idempotency-Key} support.
 */
public record BookingCreationResult(Booking booking, boolean replayed) {
}
