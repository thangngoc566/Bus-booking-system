package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.BookingIdempotencyRepository;
import com.example.busbooking.data.entity.BookingIdempotencyKeyEntity;
import com.example.busbooking.data.repository.SpringDataBookingIdempotencyRepository;
import com.example.busbooking.domain.exception.IdempotencyConflictException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public class BookingIdempotencyRepositoryAdapter implements BookingIdempotencyRepository {
    private final SpringDataBookingIdempotencyRepository repository;

    public BookingIdempotencyRepositoryAdapter(SpringDataBookingIdempotencyRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<IdempotencyRecord> findByUserIdAndKey(Long userId, String key) {
        return repository.findByUserIdAndIdempotencyKey(userId, key)
                .map(entity -> new IdempotencyRecord(
                        entity.getUserId(),
                        entity.getIdempotencyKey(),
                        entity.getRequestHash(),
                        entity.getBookingId(),
                        entity.getExpiresAt()));
    }

    @Override
    public void saveOrReplace(Long userId, String key, String requestHash, Long bookingId,
                              Instant createdAt, Instant expiresAt) {
        var existing = repository.findByUserIdAndIdempotencyKey(userId, key);
        if (existing.isPresent()) {
            BookingIdempotencyKeyEntity entity = existing.get();
            entity.replace(requestHash, bookingId, createdAt, expiresAt);
            repository.saveAndFlush(entity);
            return;
        }
        try {
            repository.saveAndFlush(new BookingIdempotencyKeyEntity(
                    userId, key, requestHash, bookingId, createdAt, expiresAt));
        } catch (DataIntegrityViolationException ex) {
            throw new IdempotencyConflictException("Concurrent duplicate request with the same Idempotency-Key");
        }
    }
}
