package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.data.entity.BookingEntity;
import com.example.busbooking.data.mapper.BookingPersistenceMapper;
import com.example.busbooking.data.repository.BookingSpecifications;
import com.example.busbooking.data.repository.SpringDataBookingRepository;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.exception.DuplicateIdempotencyKeyException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Component
public class BookingRepositoryAdapter implements BookingRepository {
    private static final String IDEMPOTENCY_UNIQUE_INDEX = "uk_bookings_user_idempotency_key";
    private static final Sort BOOKING_ORDER = Sort.by(
            Sort.Order.desc("bookedAt"),
            Sort.Order.desc("id")
    );

    private final SpringDataBookingRepository repository;
    private final BookingPersistenceMapper mapper;

    public BookingRepositoryAdapter(SpringDataBookingRepository repository, BookingPersistenceMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    @Override
    public Booking save(Booking booking) {
        try {
            return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(booking)));
        } catch (DataIntegrityViolationException exception) {
            if (booking.getIdempotencyKey() != null && isIdempotencyConstraintViolation(exception)) {
                throw new DuplicateIdempotencyKeyException(booking.getIdempotencyKey());
            }
            throw exception;
        }
    }

    @Override
    public long countConfirmedSeats(Long tripId) {
        return repository.countSeats(tripId, BookingStatus.CONFIRMED);
    }

    @Override
    public PageResult<Booking> findForAdmin(Long userId, Long tripId, BookingStatus status, PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        Page<BookingEntity> page = repository.findAll(
                BookingSpecifications.adminFilter(userId, tripId, status),
                PageRequest.of(pageQuery.page(), pageQuery.size(), BOOKING_ORDER)
        );
        return toPageResult(page, pageQuery);
    }

    @Override
    public PageResult<Booking> findByUserId(Long userId, PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        Page<BookingEntity> page = repository.findAllByUserIdOrderByBookedAtDescIdDesc(
                userId,
                PageRequest.of(pageQuery.page(), pageQuery.size())
        );
        return toPageResult(page, pageQuery);
    }

    @Override
    public Optional<Booking> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey) {
        if (userId == null || idempotencyKey == null) {
            return Optional.empty();
        }
        return repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey)
                .map(mapper::toDomain);
    }

    @Override
    public Optional<Booking> findById(Long id) {
        return repository.findById(id).map(mapper::toDomain);
    }

    @Override
    public Optional<Booking> findByIdForUpdate(Long id) {
        return repository.findByIdForUpdate(id).map(mapper::toDomain);
    }

    @Override
    public Booking updateStatus(Long id, BookingStatus status) {
        repository.updateStatus(id, status);
        return repository.findById(id).map(mapper::toDomain).orElseThrow();
    }

    private PageResult<Booking> toPageResult(Page<BookingEntity> page, PageQuery pageQuery) {
        List<Booking> items = page.getContent().stream()
                .map(mapper::toDomain)
                .toList();
        return PageResult.of(items, pageQuery, page.getTotalElements());
    }

    private static boolean isIdempotencyConstraintViolation(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException constraint
                    && "23505".equals(constraint.getSQLState())
                    && IDEMPOTENCY_UNIQUE_INDEX.equals(constraint.getConstraintName())) {
                return true;
            }
            if (cause instanceof SQLException sqlEx
                    && "23505".equals(sqlEx.getSQLState())
                    && sqlEx.getMessage() != null
                    && sqlEx.getMessage().contains(IDEMPOTENCY_UNIQUE_INDEX)) {
                return true;
            }
        }
        return false;
    }
}
