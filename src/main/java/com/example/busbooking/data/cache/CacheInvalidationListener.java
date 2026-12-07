package com.example.busbooking.data.cache;

import com.example.busbooking.business.port.cache.ReadCachePort;
import com.example.busbooking.security.UserIdentityCache;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

public class CacheInvalidationListener {
    private final ReadCachePort readCache;
    private final UserIdentityCache userCache;

    public CacheInvalidationListener(ReadCachePort readCache, UserIdentityCache userCache) {
        this.readCache = readCache;
        this.userCache = userCache;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLocationsInvalidated(CacheInvalidationEvents.LocationsInvalidatedEvent event) {
        readCache.evictAllLocations();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTripInvalidated(CacheInvalidationEvents.TripInvalidatedEvent event) {
        readCache.evictTripDetail(event.tripId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAllTripsInvalidated(CacheInvalidationEvents.AllTripsInvalidatedEvent event) {
        readCache.evictAllTrips();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUserIdentityInvalidated(CacheInvalidationEvents.UserIdentityInvalidatedEvent event) {
        userCache.evict(event.userId());
    }
}
