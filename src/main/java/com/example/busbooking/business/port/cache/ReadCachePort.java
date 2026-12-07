package com.example.busbooking.business.port.cache;

import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ReadCachePort {
    Optional<List<Location>> getLocations(String normalizedQuery);
    void putLocations(String normalizedQuery, List<Location> locations);
    Optional<PageResult<Location>> getLocationsPage(String normalizedQuery, PageRequestSpec page);
    void putLocationsPage(String normalizedQuery, PageRequestSpec page, PageResult<Location> result);

    Optional<List<Trip>> getTripSearch(Long originId, Long destinationId, LocalDate departureDate);
    void putTripSearch(Long originId, Long destinationId, LocalDate departureDate, List<Trip> trips);
    Optional<PageResult<Trip>> getTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page);
    void putTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page, PageResult<Trip> result);

    Optional<Trip> getTripDetail(Long tripId);
    void putTripDetail(Long tripId, Trip trip);

    void evictAllLocations();
    void evictTripDetail(Long tripId);
    void evictAllTrips();

    static ReadCachePort noOp() {
        return NoOpReadCachePort.INSTANCE;
    }

    final class NoOpReadCachePort implements ReadCachePort {
        private static final NoOpReadCachePort INSTANCE = new NoOpReadCachePort();

        @Override public Optional<List<Location>> getLocations(String normalizedQuery) { return Optional.empty(); }
        @Override public void putLocations(String normalizedQuery, List<Location> locations) {}
        @Override public Optional<PageResult<Location>> getLocationsPage(String normalizedQuery, PageRequestSpec page) { return Optional.empty(); }
        @Override public void putLocationsPage(String normalizedQuery, PageRequestSpec page, PageResult<Location> result) {}
        @Override public Optional<List<Trip>> getTripSearch(Long originId, Long destinationId, LocalDate departureDate) { return Optional.empty(); }
        @Override public void putTripSearch(Long originId, Long destinationId, LocalDate departureDate, List<Trip> trips) {}
        @Override public Optional<PageResult<Trip>> getTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page) { return Optional.empty(); }
        @Override public void putTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page, PageResult<Trip> result) {}
        @Override public Optional<Trip> getTripDetail(Long tripId) { return Optional.empty(); }
        @Override public void putTripDetail(Long tripId, Trip trip) {}
        @Override public void evictAllLocations() {}
        @Override public void evictTripDetail(Long tripId) {}
        @Override public void evictAllTrips() {}
    }
}
