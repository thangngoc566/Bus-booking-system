package com.example.busbooking.business.port.cache;

public interface CacheInvalidationPublisher {
    void invalidateLocations();
    void invalidateTrip(Long tripId);
    void invalidateAllTrips();
    void invalidateUser(Long userId);

    static CacheInvalidationPublisher noOp() {
        return NoOpPublisher.INSTANCE;
    }

    final class NoOpPublisher implements CacheInvalidationPublisher {
        private static final NoOpPublisher INSTANCE = new NoOpPublisher();
        @Override public void invalidateLocations() {}
        @Override public void invalidateTrip(Long tripId) {}
        @Override public void invalidateAllTrips() {}
        @Override public void invalidateUser(Long userId) {}
    }
}
