package com.example.busbooking.business.service;

import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.repository.BookingIdempotencyRepository;
import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.domain.exception.IdempotencyConflictException;
import com.example.busbooking.domain.exception.InvalidAuthInputException;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.*;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class BookingService {
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);

    private final BookingRepository bookingRepository;
    private final TripRepository tripRepository;
    private final CacheInvalidationPublisher invalidationPublisher;
    private final BookingIdempotencyRepository idempotencyRepository;
    private final BulkheadExecutor bulkheadExecutor;
    private final Clock clock;

    public BookingService(BookingRepository bookingRepository, TripRepository tripRepository) {
        this(bookingRepository, tripRepository, CacheInvalidationPublisher.noOp(),
                BookingIdempotencyRepository.noOp(), BulkheadExecutor.noOp(), Clock.systemUTC());
    }

    public BookingService(BookingRepository bookingRepository,
                          TripRepository tripRepository,
                          CacheInvalidationPublisher invalidationPublisher) {
        this(bookingRepository, tripRepository, invalidationPublisher,
                BookingIdempotencyRepository.noOp(), BulkheadExecutor.noOp(), Clock.systemUTC());
    }

    @Autowired
    public BookingService(BookingRepository bookingRepository,
                          TripRepository tripRepository,
                          CacheInvalidationPublisher invalidationPublisher,
                          BookingIdempotencyRepository idempotencyRepository,
                          BulkheadExecutor bulkheadExecutor,
                          Clock clock) {
        this.bookingRepository = bookingRepository;
        this.tripRepository = tripRepository;
        this.invalidationPublisher = invalidationPublisher != null
                ? invalidationPublisher
                : CacheInvalidationPublisher.noOp();
        this.idempotencyRepository = idempotencyRepository != null
                ? idempotencyRepository
                : BookingIdempotencyRepository.noOp();
        this.bulkheadExecutor = bulkheadExecutor != null
                ? bulkheadExecutor
                : BulkheadExecutor.noOp();
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Transactional
    public Booking create(Long userId, Long tripId, String passengerName,
                          String passengerPhone, int quantity) {
        return create(userId, tripId, passengerName, passengerPhone, quantity, null);
    }

    @Transactional
    public Booking create(Long userId, Long tripId, String passengerName,
                          String passengerPhone, int quantity, String idempotencyKey) {
        return bulkheadExecutor.execute(BulkheadExecutor.BOOKING_WRITE, () ->
                createWithIdempotency(userId, tripId, passengerName, passengerPhone, quantity, idempotencyKey));
    }

    private Booking createWithIdempotency(Long userId, Long tripId, String passengerName,
                                          String passengerPhone, int quantity, String idempotencyKey) {
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        if (normalizedKey == null) {
            return createCore(userId, tripId, passengerName, passengerPhone, quantity);
        }
        Instant now = clock.instant();
        String requestHash = hashBookingRequest(userId, tripId, passengerName, passengerPhone, quantity);
        var existing = idempotencyRepository.findByUserIdAndKey(userId, normalizedKey);
        if (existing.isPresent() && !existing.get().expiresAt().isBefore(now)) {
            var record = existing.get();
            if (!record.requestHash().equals(requestHash)) {
                throw new IdempotencyConflictException(
                        "Idempotency-Key was already used with a different booking payload");
            }
            return bookingRepository.findById(record.bookingId())
                    .orElseThrow(() -> new IdempotencyConflictException(
                            "Idempotent booking record could not be resolved"));
        }
        Booking saved = createCore(userId, tripId, passengerName, passengerPhone, quantity);
        idempotencyRepository.saveOrReplace(
                userId, normalizedKey, requestHash, saved.getId(), now, now.plus(IDEMPOTENCY_TTL));
        return saved;
    }

    private Booking createCore(Long userId, Long tripId, String passengerName,
                               String passengerPhone, int quantity) {
        if (quantity <= 0) throw new BusinessException("Quantity must be greater than zero");
        Trip trip = tripRepository.findByIdForUpdate(tripId)
                .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));
        if (trip.getStatus() != TripStatus.SCHEDULED) {
            throw new BusinessException("Trip is not available for booking");
        }
        if (trip.getAvailableSeats() < quantity) {
            throw new InsufficientSeatsException("Not enough available seats");
        }
        if (!tripRepository.updateAvailableSeats(tripId, -quantity)) {
            throw new InsufficientSeatsException("Not enough available seats");
        }
        BigDecimal total = trip.getPrice().multiply(BigDecimal.valueOf(quantity));
        Booking booking = new Booking(null, "BK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20), userId, tripId,
                passengerName, passengerPhone, quantity, trip.getPrice(), total,
                BookingStatus.CONFIRMED, LocalDateTime.now());
        Booking saved = bookingRepository.save(booking);
        invalidationPublisher.invalidateTrip(tripId);
        return saved;
    }

    @Transactional(readOnly = true)
    public Booking get(Long userId, boolean admin, Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
        verifyAccess(userId, admin, booking);
        return booking;
    }

    @Transactional(readOnly = true)
    public List<Booking> history(Long userId) {
        return bookingRepository.findByUserId(userId);
    }

    @Transactional(readOnly = true)
    public PageResult<Booking> historyPage(Long userId, PageRequestSpec page) {
        return bookingRepository.findByUserIdPage(userId, page);
    }

    @Transactional(readOnly = true)
    public List<Booking> listForAdmin(Long userId, Long tripId, BookingStatus status) {
        return bookingRepository.findForAdmin(userId, tripId, status);
    }

    @Transactional(readOnly = true)
    public PageResult<Booking> listForAdminPage(Long userId, Long tripId, BookingStatus status,
                                                PageRequestSpec page) {
        return bookingRepository.findForAdminPage(userId, tripId, status, page);
    }

    @Transactional
    public Booking cancel(Long userId, boolean admin, Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
        verifyAccess(userId, admin, booking);
        if (booking.getStatus() == BookingStatus.CANCELLED) {
            throw new BusinessException("Booking is already cancelled");
        }
        Trip trip = tripRepository.findByIdForUpdate(booking.getTripId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Trip not found with id: " + booking.getTripId()));
        if (trip.getVehicle() == null
                || trip.getAvailableSeats() + booking.getQuantity() > trip.getVehicle().seatCapacity()) {
            throw new BusinessException("Unable to restore available seats");
        }
        if (!tripRepository.updateAvailableSeats(booking.getTripId(), booking.getQuantity())) {
            throw new BusinessException("Unable to restore available seats");
        }
        Booking updated = bookingRepository.updateStatus(bookingId, BookingStatus.CANCELLED);
        invalidationPublisher.invalidateTrip(updated.getTripId());
        return updated;
    }

    private static String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }
        String trimmed = idempotencyKey.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new InvalidAuthInputException("Idempotency-Key", "Idempotency-Key must be at most 128 characters");
        }
        return trimmed;
    }

    private static String hashBookingRequest(Long userId, Long tripId, String passengerName,
                                             String passengerPhone, int quantity) {
        String canonical = String.valueOf(userId) + '|'
                + String.valueOf(tripId) + '|'
                + (passengerName == null ? "" : passengerName.trim()) + '|'
                + (passengerPhone == null ? "" : passengerPhone.trim()) + '|'
                + quantity;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void verifyAccess(Long userId, boolean admin, Booking booking) {
        if (!admin && !booking.getUserId().equals(userId)) {
            throw new ForbiddenOperationException("You do not have access to this booking");
        }
    }
}
