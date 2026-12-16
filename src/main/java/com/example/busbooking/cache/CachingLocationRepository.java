package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.domain.model.Location;
import tools.jackson.core.type.TypeReference;

import java.util.List;
import java.util.Optional;

public final class CachingLocationRepository implements LocationRepository {
    private static final String CACHE_NAME = "locations";
    private static final TypeReference<List<Location>> LOCATION_LIST_TYPE = new TypeReference<>() { };

    private final LocationRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;
    private final long ttlSeconds;

    public CachingLocationRepository(LocationRepository delegate, RedisCacheSupport cache,
                                     AfterCommitExecutor afterCommit, long ttlSeconds) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public List<Location> search(String query) {
        String version = cache.getVersion(CacheKeys.LOCATIONS_VERSION);
        if (version == null) {
            return delegate.search(query);
        }
        String key = CacheKeys.locationSearch(version, query);
        Optional<List<Location>> cached = cache.get(CACHE_NAME, key, LOCATION_LIST_TYPE);
        if (cached.isPresent()) {
            return cached.get();
        }
        List<Location> fresh = delegate.search(query);
        cache.put(CACHE_NAME, key, fresh, ttlSeconds);
        return fresh;
    }

    @Override
    public Optional<Location> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        String version = cache.getVersion(CacheKeys.LOCATIONS_VERSION);
        if (version == null) {
            return delegate.findById(id);
        }
        String key = CacheKeys.locationById(version, id);
        Optional<Location> cached = cache.get(CACHE_NAME, key, Location.class);
        if (cached.isPresent()) {
            return cached;
        }
        Optional<Location> fresh = delegate.findById(id);
        fresh.ifPresent(location -> cache.put(CACHE_NAME, key, location, ttlSeconds));
        return fresh;
    }

    @Override
    public boolean existsByIdentity(String name, String province, String address, Long excludedId) {
        return delegate.existsByIdentity(name, province, address, excludedId);
    }

    @Override
    public Location save(Location location) {
        Location saved = delegate.save(location);
        afterCommit.run(() -> {
            cache.bumpVersion(CacheKeys.LOCATIONS_VERSION);
            // Trip details/search embed origin & destination location names
            cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION);
        });
        return saved;
    }
}