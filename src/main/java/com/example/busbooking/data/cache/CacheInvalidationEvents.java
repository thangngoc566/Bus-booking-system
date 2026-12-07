package com.example.busbooking.data.cache;

public final class CacheInvalidationEvents {
    private CacheInvalidationEvents() {}

    public record LocationsInvalidatedEvent() {}
    public record TripInvalidatedEvent(Long tripId) {}
    public record AllTripsInvalidatedEvent() {}
    public record UserIdentityInvalidatedEvent(Long userId) {}
}
