package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.data.entity.TripEntity;
import com.example.busbooking.data.mapper.TripPersistenceMapper;
import com.example.busbooking.data.repository.SpringDataTripRepository;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Component
public class TripRepositoryAdapter implements TripRepository {

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private final SpringDataTripRepository springDataTripRepository;
    private final TripPersistenceMapper tripPersistenceMapper;
    private final JdbcTemplate jdbcTemplate;

    public TripRepositoryAdapter(
            SpringDataTripRepository springDataTripRepository,
            TripPersistenceMapper tripPersistenceMapper) {
        this(springDataTripRepository, tripPersistenceMapper, null);
    }

    @Autowired
    public TripRepositoryAdapter(
            SpringDataTripRepository springDataTripRepository,
            TripPersistenceMapper tripPersistenceMapper,
            JdbcTemplate jdbcTemplate) {
        this.springDataTripRepository = springDataTripRepository;
        this.tripPersistenceMapper = tripPersistenceMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public PageResult<Trip> findForAdmin(
            Long routeId,
            TripStatus status,
            LocalDate departureDate,
            PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        // Stage 1 contract implementation; Stage 2 replaces backing query with JPA Specification + SQL LIMIT/OFFSET.
        List<Trip> all = findForAdmin(routeId, status, departureDate);
        return slice(all, pageQuery);
    }

    @Override
    public PageResult<Trip> search(
            Long originId,
            Long destinationId,
            LocalDate departureDate,
            PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        // Stage 1 contract implementation; Stage 2 replaces backing query with JPA Specification + SQL LIMIT/OFFSET.
        List<Trip> all = search(originId, destinationId, departureDate);
        return slice(all, pageQuery);
    }

    @Override
    @Deprecated(since = "phase2-stage1")
    public List<Trip> findForAdmin(Long routeId, TripStatus status,
                                   LocalDate departureDate) {
        return springDataTripRepository.findForAdmin(routeId, status,
                departureDate == null ? null : departureDate.atStartOfDay(),
                departureDate == null ? null : departureDate.plusDays(1).atStartOfDay(),
                routeId == null, status == null, departureDate == null).stream()
                .map(tripPersistenceMapper::toDomain).toList();
    }

    @Override
    public Trip save(Trip trip) {
        TripEntity entity = trip.getId() == null ? new TripEntity()
                : springDataTripRepository.findById(trip.getId()).orElseThrow();
        entity.updateDetails(trip.getRouteId(), trip.getVehicleId(), trip.getDepartureTime(),
                trip.getArrivalTime(), trip.getPrice(), trip.getAvailableSeats(), trip.getStatus());
        entity = springDataTripRepository.saveAndFlush(entity);
        // Scalar foreign keys own these columns. Refresh only this trip after flushing so read-only
        // route/vehicle associations reflect changed IDs, without clearing other pending work.
        entityManager.refresh(entity);
        return tripPersistenceMapper.toDomain(entity);
    }

    @Override
    @Deprecated(since = "phase2-stage1")
    public List<Trip> search(
            Long originId,
            Long destinationId,
            LocalDate departureDate) {

        List<TripEntity> entities =
                springDataTripRepository.search(
                        originId,
                        destinationId,
                        departureDate == null ? null : departureDate.atStartOfDay(),
                        departureDate == null ? null : departureDate.plusDays(1).atStartOfDay()
                );

        return entities.stream()
                .map(tripPersistenceMapper::toDomain)
                .toList();
    }

    @Override
    public Optional<Trip> findById(Long tripId) {
        return springDataTripRepository.findDetailedById(tripId)
                .map(tripPersistenceMapper::toDomain);
    }

    @Override
    public Optional<Trip> findByIdForUpdate(Long tripId) {
        return springDataTripRepository.findByIdForUpdate(tripId)
                .map(tripPersistenceMapper::toDomain);
    }

    @Override
    public boolean updateAvailableSeats(Long tripId, int seatDelta) {
        return springDataTripRepository.updateAvailableSeats(tripId, seatDelta) == 1;
    }

    @Override
    public Optional<BigDecimal> deductSeatsIfScheduled(Long tripId, int quantity) {
        if (tripId == null || quantity <= 0) {
            return Optional.empty();
        }
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate is required for atomic seat deduction");
        }
        List<BigDecimal> prices = jdbcTemplate.query(
                """
                UPDATE trips
                SET available_seats = available_seats - ?
                WHERE id = ?
                  AND status = 'SCHEDULED'
                  AND available_seats >= ?
                RETURNING price
                """,
                (rs, rowNum) -> rs.getBigDecimal("price"),
                quantity,
                tripId,
                quantity
        );
        return prices.stream().findFirst();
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
