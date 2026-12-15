package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.data.mapper.BookingPersistenceMapper;
import com.example.busbooking.data.repository.SpringDataBookingRepository;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Component
public class BookingRepositoryAdapter implements BookingRepository {
    private final SpringDataBookingRepository repository;
    private final BookingPersistenceMapper mapper;

    public BookingRepositoryAdapter(SpringDataBookingRepository repository, BookingPersistenceMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    public Booking save(Booking booking) {
        return mapper.toDomain(repository.save(mapper.toEntity(booking)));
    }
    public long countConfirmedSeats(Long tripId) {
        return repository.countSeats(tripId, BookingStatus.CONFIRMED);
    }
    @Override
    public PageResult<Booking> findForAdmin(Long userId, Long tripId, BookingStatus status, PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        // Stage 1 contract implementation; Stage 2 replaces backing query with JPA Specification + SQL LIMIT/OFFSET.
        return slice(findForAdmin(userId, tripId, status), pageQuery);
    }
    @Override
    public PageResult<Booking> findByUserId(Long userId, PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        // Stage 1 contract implementation; Stage 2 replaces backing query with DB-level Pageable query.
        return slice(findByUserId(userId), pageQuery);
    }
    @Deprecated(since = "phase2-stage1")
    public List<Booking> findForAdmin(Long userId, Long tripId, BookingStatus status) {
        return repository.findForAdmin(userId, tripId, status, userId == null, tripId == null, status == null)
                .stream().map(mapper::toDomain).toList();
    }
    public Optional<Booking> findById(Long id) {
        return repository.findById(id).map(mapper::toDomain);
    }
    public Optional<Booking> findByIdForUpdate(Long id) {
        return repository.findByIdForUpdate(id).map(mapper::toDomain);
    }
    @Deprecated(since = "phase2-stage1")
    public List<Booking> findByUserId(Long userId) {
        return repository.findAllByUserIdOrderByBookedAtDesc(userId).stream().map(mapper::toDomain).toList();
    }
    public Booking updateStatus(Long id, BookingStatus status) {
        repository.updateStatus(id, status);
        return repository.findById(id).map(mapper::toDomain).orElseThrow();
    }

    private static <T> PageResult<T> slice(List<T> all, PageQuery pageQuery) {
        long total = all.size();
        long start = pageQuery.offset();
        if (start >= total) {
            return PageResult.of(List.of(), pageQuery, total);
        }
        int fromIndex = Math.toIntExact(start);
        int toIndex = (int) Math.min(total, start + pageQuery.size());
        return PageResult.of(all.subList(fromIndex, toIndex), pageQuery, total);
    }
}
