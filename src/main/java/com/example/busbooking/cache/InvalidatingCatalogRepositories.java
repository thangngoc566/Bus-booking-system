package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.OperatorRepository;
import com.example.busbooking.business.port.repository.RouteRepository;
import com.example.busbooking.business.port.repository.VehicleRepository;
import com.example.busbooking.domain.enums.OperatorStatus;
import com.example.busbooking.domain.enums.RouteStatus;
import com.example.busbooking.domain.enums.VehicleStatus;
import com.example.busbooking.domain.model.Operator;
import com.example.busbooking.domain.model.Route;
import com.example.busbooking.domain.model.Vehicle;

import java.util.List;
import java.util.Optional;

final class InvalidatingCatalogRepositories {
    private InvalidatingCatalogRepositories() { }

    static final class RouteDecorator implements RouteRepository {
        private final RouteRepository delegate;
        private final RedisCacheSupport cache;
        private final AfterCommitExecutor afterCommit;

        RouteDecorator(RouteRepository delegate, RedisCacheSupport cache, AfterCommitExecutor afterCommit) {
            this.delegate = delegate;
            this.cache = cache;
            this.afterCommit = afterCommit;
        }

        @Override public List<Route> search(Long originId, Long destinationId, RouteStatus status) { return delegate.search(originId, destinationId, status); }
        @Override public Optional<Route> findById(Long id) { return delegate.findById(id); }
        @Override public Optional<Route> findByIdForUpdate(Long id) { return delegate.findByIdForUpdate(id); }
        @Override public boolean existsByEndpoints(Long originId, Long destinationId, Long excludedId) { return delegate.existsByEndpoints(originId, destinationId, excludedId); }
        @Override public boolean hasAnyTrips(Long id) { return delegate.hasAnyTrips(id); }
        @Override public boolean hasOperationalTrips(Long id) { return delegate.hasOperationalTrips(id); }

        @Override
        public Route save(Route route) {
            Route saved = delegate.save(route);
            afterCommit.run(() -> cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION));
            return saved;
        }
    }

    static final class VehicleDecorator implements VehicleRepository {
        private final VehicleRepository delegate;
        private final RedisCacheSupport cache;
        private final AfterCommitExecutor afterCommit;

        VehicleDecorator(VehicleRepository delegate, RedisCacheSupport cache, AfterCommitExecutor afterCommit) {
            this.delegate = delegate;
            this.cache = cache;
            this.afterCommit = afterCommit;
        }

        @Override public List<Vehicle> search(String query, Long operatorId, VehicleStatus status) { return delegate.search(query, operatorId, status); }
        @Override public Optional<Vehicle> findById(Long id) { return delegate.findById(id); }
        @Override public Optional<Vehicle> findByIdForUpdate(Long id) { return delegate.findByIdForUpdate(id); }
        @Override public boolean existsByLicensePlate(String licensePlate, Long excludedId) { return delegate.existsByLicensePlate(licensePlate, excludedId); }
        @Override public boolean hasAnyTrips(Long id) { return delegate.hasAnyTrips(id); }
        @Override public boolean hasOperationalTrips(Long id) { return delegate.hasOperationalTrips(id); }

        @Override
        public Vehicle save(Vehicle vehicle) {
            Vehicle saved = delegate.save(vehicle);
            afterCommit.run(() -> cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION));
            return saved;
        }
    }

    static final class OperatorDecorator implements OperatorRepository {
        private final OperatorRepository delegate;
        private final RedisCacheSupport cache;
        private final AfterCommitExecutor afterCommit;

        OperatorDecorator(OperatorRepository delegate, RedisCacheSupport cache, AfterCommitExecutor afterCommit) {
            this.delegate = delegate;
            this.cache = cache;
            this.afterCommit = afterCommit;
        }

        @Override public List<Operator> search(String query, OperatorStatus status) { return delegate.search(query, status); }
        @Override public Optional<Operator> findByIdForUpdate(Long id) { return delegate.findByIdForUpdate(id); }
        @Override public boolean existsByName(String name, Long excludedId) { return delegate.existsByName(name, excludedId); }
        @Override public boolean existsByEmail(String email, Long excludedId) { return delegate.existsByEmail(email, excludedId); }
        @Override public boolean hasOperationalDependencies(Long id) { return delegate.hasOperationalDependencies(id); }

        @Override
        public Operator save(Operator operator) {
            Operator saved = delegate.save(operator);
            afterCommit.run(() -> cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION));
            return saved;
        }
    }
}