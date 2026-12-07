package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;

import java.util.List;
import java.util.Optional;

public interface BookingRepository {
    long countConfirmedSeats(Long tripId);
    List<Booking> findForAdmin(Long userId, Long tripId, com.example.busbooking.domain.enums.BookingStatus status);

    default PageResult<Booking> findForAdminPage(Long userId, Long tripId,
                                                 com.example.busbooking.domain.enums.BookingStatus status,
                                                 PageRequestSpec page) {
        return PageResult.slice(findForAdmin(userId, tripId, status), page);
    }

    Booking save(Booking booking);
    Optional<Booking> findById(Long bookingId);
    Optional<Booking> findByIdForUpdate(Long bookingId);
    List<Booking> findByUserId(Long userId);

    default PageResult<Booking> findByUserIdPage(Long userId, PageRequestSpec page) {
        return PageResult.slice(findByUserId(userId), page);
    }
    Booking updateStatus(Long bookingId, com.example.busbooking.domain.enums.BookingStatus status);
}
