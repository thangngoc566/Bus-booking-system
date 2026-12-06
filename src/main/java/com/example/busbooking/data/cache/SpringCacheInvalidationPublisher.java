package com.example.busbooking.data.cache;

import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import org.springframework.context.ApplicationEventPublisher;

public class SpringCacheInvalidationPublisher implements CacheInvalidationPublisher {
    private final ApplicationEventPublisher events;

    public SpringCacheInvalidationPublisher(ApplicationEventPublisher events) {
        this.events = events;
    }

    @Override
    public void invalidateLocations() {
        events.publishEvent(new CacheInvalidationEvents.LocationsInvalidatedEvent());
    }

    @Override
    public void invalidateTrip(Long tripId) {
        events.publishEvent(new CacheInvalidationEvents.TripInvalidatedEvent(tripId));
    }

    @Override
    public void invalidateAllTrips() {
        events.publishEvent(new CacheInvalidationEvents.AllTripsInvalidatedEvent());
    }

    @Override
    public void invalidateUser(Long userId) {
        if (userId != null) {
            events.publishEvent(new CacheInvalidationEvents.UserIdentityInvalidatedEvent(userId));
        }
    }
}
