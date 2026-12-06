package com.example.busbooking.business.service;

import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.cache.ReadCachePort;
import org.springframework.beans.factory.annotation.Autowired;

import com.example.busbooking.business.command.SaveLocationCommand;
import com.example.busbooking.business.port.repository.LocationRepository;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.DuplicateLocationException;
import com.example.busbooking.domain.exception.ResourceNotFoundException;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
public class LocationService {
    private final LocationRepository locations;
    private final ReadCachePort readCache;
    private final CacheInvalidationPublisher invalidationPublisher;

    public LocationService(LocationRepository locations) {
        this(locations, ReadCachePort.noOp(), CacheInvalidationPublisher.noOp());
    }

    @Autowired
    public LocationService(
            LocationRepository locations,
            ReadCachePort readCache,
            CacheInvalidationPublisher invalidationPublisher) {
        this.locations = locations;
        this.readCache = readCache != null ? readCache : ReadCachePort.noOp();
        this.invalidationPublisher = invalidationPublisher != null
                ? invalidationPublisher
                : CacheInvalidationPublisher.noOp();
    }

    @Transactional(readOnly = true)
    public List<Location> search(String query) {
        String normalizedQuery = normalizeQuery(query);
        return readCache.getLocations(normalizedQuery)
                .orElseGet(() -> {
                    List<Location> result = locations.search(normalizedQuery);
                    readCache.putLocations(normalizedQuery, result);
                    return result;
                });
    }

    @Transactional(readOnly = true)
    public PageResult<Location> searchPage(String query, PageRequestSpec page) {
        String normalizedQuery = normalizeQuery(query);
        return readCache.getLocationsPage(normalizedQuery, page)
                .orElseGet(() -> {
                    PageResult<Location> result = locations.searchPage(normalizedQuery, page);
                    readCache.putLocationsPage(normalizedQuery, page, result);
                    return result;
                });
    }

    @Transactional
    public Location create(SaveLocationCommand command) {
        Location location = normalize(command, null);
        requireUnique(location, null);
        Location saved = locations.save(location);
        invalidationPublisher.invalidateLocations();
        return saved;
    }

    @Transactional
    public Location update(Long locationId, SaveLocationCommand command) {
        if (locationId == null || locationId <= 0) {
            throw new ResourceNotFoundException("Location not found with id: " + locationId);
        }
        locations.findById(locationId)
                .orElseThrow(() -> new ResourceNotFoundException("Location not found with id: " + locationId));
        Location location = normalize(command, locationId);
        requireUnique(location, locationId);
        Location saved = locations.save(location);
        invalidationPublisher.invalidateLocations();
        invalidationPublisher.invalidateAllTrips();
        return saved;
    }

    private void requireUnique(Location location, Long excludedId) {
        if (locations.existsByIdentity(location.name(), location.province(), location.address(), excludedId)) {
            throw new DuplicateLocationException();
        }
    }

    private Location normalize(SaveLocationCommand command, Long id) {
        if (command == null) {
            throw new BusinessException("Location data is required");
        }
        String name = normalizeRequired(command.name(), "name", 100);
        String province = normalizeRequired(command.province(), "province", 100);
        String address = normalizeRequired(command.address(), "address", 255);
        return new Location(id, name, province, address);
    }

    private String normalizeQuery(String query) {
        if (query == null || query.isBlank()) return "";
        String normalized = normalizeWhitespace(query);
        if (normalized.length() > 100) {
            throw new BusinessException("Location search query must not exceed 100 characters");
        }
        return normalized;
    }

    private String normalizeRequired(String value, String field, int maxLength) {
        if (value == null) throw new BusinessException(field + " is required");
        String normalized = normalizeWhitespace(value);
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new BusinessException(field + " must contain between 1 and " + maxLength + " characters");
        }
        return normalized;
    }

    private String normalizeWhitespace(String value) {
        return value.strip().replaceAll("\\s+", " ");
    }
}
