package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.VehicleRepository;
import com.example.busbooking.domain.enums.VehicleStatus;
import com.example.busbooking.domain.model.Vehicle;
import tools.jackson.core.type.TypeReference;

import java.util.List;
import java.util.Optional;

public final class CachingVehicleRepository implements VehicleRepository {
    private static final String CACHE_NAME = "vehicles";
    private static final TypeReference<List<Vehicle>> VEHICLE_LIST_TYPE = new TypeReference<>() { };

    private final VehicleRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;
    private final long ttlSeconds;

    public CachingVehicleRepository(VehicleRepository delegate, RedisCacheSupport cache,
                                    AfterCommitExecutor afterCommit, long ttlSeconds) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public List<Vehicle> search(String query, Long operatorId, VehicleStatus status) {
        String version = cache.getVersion(CacheKeys.VEHICLES_VERSION);
        if (version == null) {
            return delegate.search(query, operatorId, status);
        }
        String key = CacheKeys.vehicleSearch(version, query, operatorId, status);
        return cache.getOrLoad(CACHE_NAME, key, VEHICLE_LIST_TYPE, ttlSeconds,
                () -> delegate.search(query, operatorId, status));
    }

    @Override
    public Optional<Vehicle> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        String version = cache.getVersion(CacheKeys.VEHICLES_VERSION);
        if (version == null) {
            return delegate.findById(id);
        }
        String key = CacheKeys.vehicleById(version, id);
        return cache.getOrLoadOptional(CACHE_NAME, key, Vehicle.class, ttlSeconds,
                () -> delegate.findById(id));
    }

    @Override
    public Optional<Vehicle> findByIdForUpdate(Long id) {
        return delegate.findByIdForUpdate(id);
    }

    @Override
    public boolean existsByLicensePlate(String licensePlate, Long excludedId) {
        return delegate.existsByLicensePlate(licensePlate, excludedId);
    }

    @Override
    public boolean hasAnyTrips(Long id) {
        return delegate.hasAnyTrips(id);
    }

    @Override
    public boolean hasOperationalTrips(Long id) {
        return delegate.hasOperationalTrips(id);
    }

    @Override
    public Vehicle save(Vehicle vehicle) {
        Vehicle saved = delegate.save(vehicle);
        afterCommit.run(() -> {
            cache.bumpVersion(CacheKeys.VEHICLES_VERSION);
            cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION);
        });
        return saved;
    }
}