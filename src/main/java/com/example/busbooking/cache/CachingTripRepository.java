package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.RouteSummary;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.model.VehicleSummary;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public final class CachingTripRepository implements TripRepository {
    private static final String DETAIL_CACHE = "trip_detail";
    private static final String SEARCH_CACHE = "trip_search";
    private static final TypeReference<List<CachedTrip>> TRIP_LIST_TYPE = new TypeReference<>() { };
    private static final TypeReference<PageResult<CachedTrip>> TRIP_PAGE_TYPE = new TypeReference<>() { };

    private final TripRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;
    private final long detailTtlSeconds;
    private final long searchTtlSeconds;

    public CachingTripRepository(TripRepository delegate, RedisCacheSupport cache,
                                 AfterCommitExecutor afterCommit,
                                 long detailTtlSeconds, long searchTtlSeconds) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
        this.detailTtlSeconds = detailTtlSeconds;
        this.searchTtlSeconds = searchTtlSeconds;
    }

    @Override
    public PageResult<Trip> findForAdmin(Long routeId, TripStatus status,
                                         LocalDate departureDate, PageQuery pageQuery) {
        return delegate.findForAdmin(routeId, status, departureDate, pageQuery);
    }

    @Override
    @Deprecated(since = "phase2-stage1")
    public List<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate) {
        return delegate.findForAdmin(routeId, status, departureDate);
    }

    @Override
    public PageResult<Trip> search(Long originId, Long destinationId,
                                   LocalDate departureDate, PageQuery pageQuery) {
        if (pageQuery == null) {
            return delegate.search(originId, destinationId, departureDate, null);
        }
        String catalogVer = cache.getVersion(CacheKeys.TRIP_CATALOG_VERSION);
        String searchVer = catalogVer == null ? null : cache.getVersion(CacheKeys.TRIP_SEARCH_VERSION);
        if (catalogVer == null || searchVer == null) {
            return delegate.search(originId, destinationId, departureDate, pageQuery);
        }
        String key = CacheKeys.tripSearch(
                catalogVer, searchVer, originId, destinationId, departureDate,
                pageQuery.page(), pageQuery.size());
        Optional<PageResult<CachedTrip>> cached = cache.get(SEARCH_CACHE, key, TRIP_PAGE_TYPE);
        if (cached.isPresent()) {
            return cached.get().map(CachedTrip::toDomain);
        }
        PageResult<Trip> fresh = delegate.search(originId, destinationId, departureDate, pageQuery);
        cache.put(SEARCH_CACHE, key, fresh.map(CachedTrip::from), searchTtlSeconds);
        return fresh;
    }

    @Override
    @Deprecated(since = "phase2-stage1")
    public List<Trip> search(Long originId, Long destinationId, LocalDate departureDate) {
        String catalogVer = cache.getVersion(CacheKeys.TRIP_CATALOG_VERSION);
        String searchVer = catalogVer == null ? null : cache.getVersion(CacheKeys.TRIP_SEARCH_VERSION);
        if (catalogVer == null || searchVer == null) {
            return delegate.search(originId, destinationId, departureDate);
        }
        String key = CacheKeys.tripSearch(catalogVer, searchVer, originId, destinationId, departureDate);
        Optional<List<CachedTrip>> cached = cache.get(SEARCH_CACHE, key, TRIP_LIST_TYPE);
        if (cached.isPresent()) {
            return cached.get().stream().map(CachedTrip::toDomain).toList();
        }
        List<Trip> fresh = delegate.search(originId, destinationId, departureDate);
        cache.put(SEARCH_CACHE, key, fresh.stream().map(CachedTrip::from).toList(), searchTtlSeconds);
        return fresh;
    }

    @Override
    public Optional<Trip> findById(Long tripId) {
        if (tripId == null) {
            return Optional.empty();
        }
        String catalogVer = cache.getVersion(CacheKeys.TRIP_CATALOG_VERSION);
        if (catalogVer == null) {
            return delegate.findById(tripId);
        }
        String key = CacheKeys.tripDetail(catalogVer, tripId);
        Optional<CachedTrip> cached = cache.get(DETAIL_CACHE, key, CachedTrip.class);
        if (cached.isPresent()) {
            return Optional.of(cached.get().toDomain());
        }
        Optional<Trip> fresh = delegate.findById(tripId);
        fresh.ifPresent(trip -> cache.put(DETAIL_CACHE, key, CachedTrip.from(trip), detailTtlSeconds));
        return fresh;
    }

    @Override
    public Optional<Trip> findByIdForUpdate(Long tripId) {
        // Never cache locking reads used inside booking/update transactions
        return delegate.findByIdForUpdate(tripId);
    }

    @Override
    public Optional<Trip> findScalarById(Long tripId) {
        // Bypass cache: used to classify booking rejection reasons directly against PostgreSQL
        return delegate.findScalarById(tripId);
    }

    @Override
    public Trip save(Trip trip) {
        Trip saved = delegate.save(trip);
        Long affectedId = saved != null && saved.getId() != null
                ? saved.getId()
                : (trip != null ? trip.getId() : null);
        afterCommit.run(() -> evictTrip(affectedId));
        return saved;
    }

    @Override
    public boolean updateAvailableSeats(Long tripId, int seatDelta) {
        boolean updated = delegate.updateAvailableSeats(tripId, seatDelta);
        if (updated) {
            afterCommit.run(() -> evictTrip(tripId));
        }
        return updated;
    }

    @Override
    public Optional<BigDecimal> deductSeatsIfScheduled(Long tripId, int quantity) {
        Optional<BigDecimal> unitPrice = delegate.deductSeatsIfScheduled(tripId, quantity);
        if (unitPrice.isPresent()) {
            afterCommit.run(() -> evictTrip(tripId));
        }
        return unitPrice;
    }

    private void evictTrip(Long tripId) {
        if (tripId != null) {
            String catalogVer = cache.getVersion(CacheKeys.TRIP_CATALOG_VERSION);
            if (catalogVer != null) {
                cache.delete(CacheKeys.tripDetail(catalogVer, tripId));
            }
        }
        cache.bumpVersion(CacheKeys.TRIP_SEARCH_VERSION);
    }

    record CachedTrip(
            Long id,
            Long routeId,
            Long vehicleId,
            LocalDateTime departureTime,
            LocalDateTime arrivalTime,
            BigDecimal price,
            int availableSeats,
            TripStatus status,
            RouteSummary route,
            VehicleSummary vehicle
    ) {
        static CachedTrip from(Trip trip) {
            return new CachedTrip(
                    trip.getId(), trip.getRouteId(), trip.getVehicleId(),
                    trip.getDepartureTime(), trip.getArrivalTime(),
                    trip.getPrice(), trip.getAvailableSeats(), trip.getStatus(),
                    trip.getRoute(), trip.getVehicle()
            );
        }

        Trip toDomain() {
            return new Trip(id, routeId, vehicleId, departureTime, arrivalTime,
                    price, availableSeats, status, route, vehicle);
        }
    }
}