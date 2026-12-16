package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.OperatorRepository;
import com.example.busbooking.domain.enums.OperatorStatus;
import com.example.busbooking.domain.model.Operator;
import tools.jackson.core.type.TypeReference;

import java.util.List;
import java.util.Optional;

public final class CachingOperatorRepository implements OperatorRepository {
    private static final String CACHE_NAME = "operators";
    private static final TypeReference<List<Operator>> OPERATOR_LIST_TYPE = new TypeReference<>() { };

    private final OperatorRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;
    private final long ttlSeconds;

    public CachingOperatorRepository(OperatorRepository delegate, RedisCacheSupport cache,
                                     AfterCommitExecutor afterCommit, long ttlSeconds) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public List<Operator> search(String query, OperatorStatus status) {
        String version = cache.getVersion(CacheKeys.OPERATORS_VERSION);
        if (version == null) {
            return delegate.search(query, status);
        }
        String key = CacheKeys.operatorSearch(version, query, status);
        return cache.getOrLoad(CACHE_NAME, key, OPERATOR_LIST_TYPE, ttlSeconds,
                () -> delegate.search(query, status));
    }

    @Override
    public Optional<Operator> findByIdForUpdate(Long id) {
        return delegate.findByIdForUpdate(id);
    }

    @Override
    public boolean existsByName(String name, Long excludedId) {
        return delegate.existsByName(name, excludedId);
    }

    @Override
    public boolean existsByEmail(String email, Long excludedId) {
        return delegate.existsByEmail(email, excludedId);
    }

    @Override
    public boolean hasOperationalDependencies(Long id) {
        return delegate.hasOperationalDependencies(id);
    }

    @Override
    public Operator save(Operator operator) {
        Operator saved = delegate.save(operator);
        afterCommit.run(() -> {
            cache.bumpVersion(CacheKeys.OPERATORS_VERSION);
            // Vehicles embed OperatorSummary; trips embed operator metadata
            cache.bumpVersion(CacheKeys.VEHICLES_VERSION);
            cache.bumpVersion(CacheKeys.TRIP_CATALOG_VERSION);
        });
        return saved;
    }
}