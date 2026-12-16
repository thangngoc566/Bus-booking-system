package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.RouteRepository;
import com.example.busbooking.domain.enums.RouteStatus;
import com.example.busbooking.domain.model.Route;
import tools.jackson.core.type.TypeReference;

import java.util.List;
import java.util.Optional;

public final class CachingRouteRepository implements RouteRepository {
    private static final String CACHE_NAME = "routes";
    private static final TypeReference<List<Route>> ROUTE_LIST_TYPE = new TypeReference<>() { };

    private final RouteRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;
    private final long ttlSeconds;

    public CachingRouteRepository(RouteRepository delegate, RedisCacheSupport cache,
                                  AfterCommitExecutor afterCommit, long ttlSeconds) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public List<Route> search(Long originId, Long destinationId, RouteStatus status) {
        String version = cache.getVersion(CacheKeys.ROUTES_VERSION);
        if (version == null) {
            return delegate.search(originId, destinationId, status);
        }
        String key = CacheKeys.routeSearch(version, originId, destinationId, status);
        return cache.getOrLoad(CACHE_NAME, key, ROUTE_LIST_TYPE, ttlSeconds,
                () -> delegate.search(originId, destinationId, status));
    }

    @Override
    public Optional<Route> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        String version = cache.getVersion(CacheKeys.ROUTES_VERSION);
        if (version == null) {
            return delegate.findById(id);
        }
        String key = CacheKeys.routeById(version, id);
        return cache.getOrLoadOptional(CACHE_NAME, key, Route.class, ttlSeconds,
                () -> delegate.findById(id));
    }

    @Override
    public Optional<Route> findByIdForUpdate(Long id) {
        return delegate.findByIdForUpdate(id);
    }

    @Override
    public boolean existsByEndpoints(Long originId, Long destinationId, Long excludedId) {
        return delegate.existsByEndpoints(originId, destinationId, excludedId);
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
    public Route save(Route route) {
        Route saved = delegate.save(route);
        afterCommit.run(() -> {
            cache.bumpVersion(CacheKeys.ROUTES_VERSION);
            cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION);
        });
        return saved;
    }
}