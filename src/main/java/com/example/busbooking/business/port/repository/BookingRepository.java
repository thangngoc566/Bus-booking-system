package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;

import java.util.Optional;

public interface BookingRepository {
    long countConfirmedSeats(Long tripId);

    PageResult<Booking> findForAdmin(Long userId, Long tripId, BookingStatus status, PageQuery pageQuery);

    PageResult<Booking> findByUserId(Long userId, PageQuery pageQuery);

    Optional<Booking> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);

    Booking save(Booking booking);

    Optional<Booking> findById(Long bookingId);

    Optional<Booking> findByIdForUpdate(Long bookingId);

    Booking updateStatus(Long bookingId, BookingStatus status);
}
