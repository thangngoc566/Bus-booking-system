package com.example.busbooking.business.service;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.result.BookingCreationResult;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.DuplicateIdempotencyKeyException;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.exception.IdempotencyConflictException;
import com.example.busbooking.domain.exception.InsufficientSeatsException;
import com.example.busbooking.domain.exception.ResourceNotFoundException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class BookingService {
    public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final BookingRepository bookingRepository;
    private final TripRepository tripRepository;
    private final TransactionOperations writeTransactions;
    private final TransactionOperations readTransactions;

    public BookingService(BookingRepository bookingRepository, TripRepository tripRepository) {
        this(bookingRepository, tripRepository, TransactionOperations.withoutTransaction(),
                TransactionOperations.withoutTransaction());
    }

    @Autowired
    public BookingService(
            BookingRepository bookingRepository,
            TripRepository tripRepository,
            PlatformTransactionManager transactionManager) {
        this(bookingRepository, tripRepository,
                new TransactionTemplate(transactionManager),
                readOnlyTemplate(transactionManager));
    }

    private BookingService(
            BookingRepository bookingRepository,
            TripRepository tripRepository,
            TransactionOperations writeTransactions,
            TransactionOperations readTransactions) {
        this.bookingRepository = bookingRepository;
        this.tripRepository = tripRepository;
        this.writeTransactions = writeTransactions;
        this.readTransactions = readTransactions;
    }

    private static TransactionTemplate readOnlyTemplate(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    public Booking create(Long userId, Long tripId, String passengerName,
                          String passengerPhone, int quantity) {
        return create(userId, tripId, passengerName, passengerPhone, quantity, null).booking();
    }

    /**
     * Creates a booking using a single atomic conditional seat deduction ({@code UPDATE ... RETURNING price})
     * and optional per-user {@code Idempotency-Key} replay protection.
     * <p>
     * Transaction demarcation is handled explicitly so a concurrent unique-constraint collision on
     * {@code (user_id, idempotency_key)} cleanly rolls back any duplicate seat deduction before
     * replaying the committed booking in a fresh read-only transaction.
     */
    public BookingCreationResult create(Long userId, Long tripId, String passengerName,
                                        String passengerPhone, int quantity, String idempotencyKey) {
        if (quantity <= 0) {
            throw new BusinessException("Quantity must be greater than zero");
        }
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);

        if (normalizedKey != null) {
            Optional<Booking> existing = findExistingIdempotentBooking(userId, normalizedKey);
            if (existing.isPresent()) {
                return replayValidated(existing.get(), tripId, passengerName, passengerPhone, quantity);
            }
        }

        try {
            return writeTransactions.execute(status -> createWithinTransaction(
                    userId, tripId, passengerName, passengerPhone, quantity, normalizedKey));
        } catch (DuplicateIdempotencyKeyException duplicate) {
            Booking committed = findExistingIdempotentBooking(userId, normalizedKey)
                    .orElseThrow(() -> duplicate);
            return replayValidated(committed, tripId, passengerName, passengerPhone, quantity);
        }
    }

    private BookingCreationResult createWithinTransaction(
            Long userId,
            Long tripId,
            String passengerName,
            String passengerPhone,
            int quantity,
            String normalizedKey) {
        Optional<BigDecimal> deductedUnitPrice = tripRepository.deductSeatsIfScheduled(tripId, quantity);
        if (deductedUnitPrice.isEmpty()) {
            // Handle concurrent same-key retry on the final seat: if the winner just committed
            // with this exact key, replay that booking rather than surfacing a spurious 409.
            if (normalizedKey != null) {
                Optional<Booking> committed = bookingRepository.findByUserIdAndIdempotencyKey(userId, normalizedKey);
                if (committed.isPresent()) {
                    return replayValidated(committed.get(), tripId, passengerName, passengerPhone, quantity);
                }
            }
            Trip trip = tripRepository.findScalarById(tripId)
                    .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));
            if (trip.getStatus() != TripStatus.SCHEDULED) {
                throw new BusinessException("Trip is not available for booking");
            }
            throw new InsufficientSeatsException("Not enough available seats");
        }

        BigDecimal unitPrice = deductedUnitPrice.get();
        BigDecimal total = unitPrice.multiply(BigDecimal.valueOf(quantity));
        Booking booking = new Booking(
                null,
                "BK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                userId,
                tripId,
                passengerName,
                passengerPhone,
                quantity,
                unitPrice,
                total,
                BookingStatus.CONFIRMED,
                LocalDateTime.now(),
                normalizedKey
        );
        return new BookingCreationResult(bookingRepository.save(booking), false);
    }

    private Optional<Booking> findExistingIdempotentBooking(Long userId, String normalizedKey) {
        return readTransactions.execute(status ->
                bookingRepository.findByUserIdAndIdempotencyKey(userId, normalizedKey));
    }

    private static BookingCreationResult replayValidated(
            Booking existing,
            Long tripId,
            String passengerName,
            String passengerPhone,
            int quantity) {
        if (!Objects.equals(existing.getTripId(), tripId)
                || existing.getQuantity() != quantity
                || !Objects.equals(existing.getPassengerName(), passengerName)
                || !Objects.equals(existing.getPassengerPhone(), passengerPhone)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key was already used with different booking parameters");
        }
        return new BookingCreationResult(existing, true);
    }

    private static String normalizeIdempotencyKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.strip();
        if (trimmed.isEmpty() || trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new BusinessException(
                    "Idempotency-Key must be between 1 and " + MAX_IDEMPOTENCY_KEY_LENGTH + " non-blank characters");
        }
        return trimmed;
    }

    @Transactional(readOnly = true)
    public Booking get(Long userId, boolean admin, Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
        verifyAccess(userId, admin, booking);
        return booking;
    }

    @Transactional(readOnly = true)
    public PageResult<Booking> history(Long userId, PageQuery pageQuery) {
        return bookingRepository.findByUserId(userId, pageQuery == null ? PageQuery.firstPage() : pageQuery);
    }

    @Transactional(readOnly = true)
    public PageResult<Booking> listForAdmin(Long userId, Long tripId, BookingStatus status, PageQuery pageQuery) {
        return bookingRepository.findForAdmin(userId, tripId, status,
                pageQuery == null ? PageQuery.firstPage() : pageQuery);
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
        if (trip.getVehicle() != null
                && trip.getAvailableSeats() + booking.getQuantity() > trip.getVehicle().seatCapacity()) {
            throw new BusinessException("Unable to restore available seats");
        }
        // Capacity upper bound is also enforced atomically in PostgreSQL by updateAvailableSeats.
        if (!tripRepository.updateAvailableSeats(booking.getTripId(), booking.getQuantity())) {
            throw new BusinessException("Unable to restore available seats");
        }
        return bookingRepository.updateStatus(bookingId, BookingStatus.CANCELLED);
    }

    private void verifyAccess(Long userId, boolean admin, Booking booking) {
        if (!admin && !booking.getUserId().equals(userId)) {
            throw new ForbiddenOperationException("You do not have access to this booking");
        }
    }
}
