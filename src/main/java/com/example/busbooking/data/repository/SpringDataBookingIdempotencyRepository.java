package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.BookingIdempotencyKeyEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;

public interface SpringDataBookingIdempotencyRepository extends JpaRepository<BookingIdempotencyKeyEntity, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<BookingIdempotencyKeyEntity> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);
}
