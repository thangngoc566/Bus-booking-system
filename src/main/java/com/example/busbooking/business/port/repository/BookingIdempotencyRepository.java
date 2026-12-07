package com.example.busbooking.business.port.repository;

import java.time.Instant;
import java.util.Optional;

public interface BookingIdempotencyRepository {
    record IdempotencyRecord(Long userId, String key, String requestHash, Long bookingId, Instant expiresAt) {}

    Optional<IdempotencyRecord> findByUserIdAndKey(Long userId, String key);

    void saveOrReplace(Long userId, String key, String requestHash, Long bookingId,
                       Instant createdAt, Instant expiresAt);

    static BookingIdempotencyRepository noOp() {
        return NoOpBookingIdempotencyRepository.INSTANCE;
    }

    final class NoOpBookingIdempotencyRepository implements BookingIdempotencyRepository {
        private static final NoOpBookingIdempotencyRepository INSTANCE = new NoOpBookingIdempotencyRepository();

        @Override
        public Optional<IdempotencyRecord> findByUserIdAndKey(Long userId, String key) {
            return Optional.empty();
        }

        @Override
        public void saveOrReplace(Long userId, String key, String requestHash, Long bookingId,
                                  Instant createdAt, Instant expiresAt) {
        }
    }
}
