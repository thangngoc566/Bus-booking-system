package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.data.entity.TripEntity;
import com.example.busbooking.data.mapper.TripPersistenceMapper;
import com.example.busbooking.data.repository.SpringDataTripRepository;
import com.example.busbooking.data.repository.TripSpecifications;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Component
public class TripRepositoryAdapter implements TripRepository {

    private static final Sort TRIP_ORDER = Sort.by(
            Sort.Order.asc("departureTime"),
            Sort.Order.asc("id")
    );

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
        Page<TripEntity> page = springDataTripRepository.findAll(
                TripSpecifications.adminFilter(routeId, status, departureDate),
                PageRequest.of(pageQuery.page(), pageQuery.size(), TRIP_ORDER)
        );
        return toPageResult(page, pageQuery);
    }

    @Override
    public PageResult<Trip> search(
            Long originId,
            Long destinationId,
            LocalDate departureDate,
            PageQuery pageQuery) {
        Objects.requireNonNull(pageQuery, "pageQuery must not be null");
        Page<TripEntity> page = springDataTripRepository.findAll(
                TripSpecifications.publicSearch(originId, destinationId, departureDate),
                PageRequest.of(pageQuery.page(), pageQuery.size(), TRIP_ORDER)
        );
        return toPageResult(page, pageQuery);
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
    public Optional<Trip> findById(Long tripId) {
        return springDataTripRepository.findDetailedById(tripId)
                .map(tripPersistenceMapper::toDomain);
    }

    @Override
    public Optional<Trip> findScalarById(Long tripId) {
        return springDataTripRepository.findById(tripId)
                .map(tripPersistenceMapper::toDomainWithoutSummaries);
    }

    @Override
    public Optional<Trip> findByIdForUpdate(Long tripId) {
        return springDataTripRepository.findByIdForUpdate(tripId)
                .map(tripPersistenceMapper::toDomainWithoutSummaries);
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

    private PageResult<Trip> toPageResult(Page<TripEntity> page, PageQuery pageQuery) {
        List<Trip> items = page.getContent().stream()
                .map(tripPersistenceMapper::toDomain)
                .toList();
        return PageResult.of(items, pageQuery, page.getTotalElements());
    }
}
