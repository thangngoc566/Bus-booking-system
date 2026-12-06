package com.example.busbooking.data.cache;

import com.example.busbooking.business.port.cache.ReadCachePort;
import com.example.busbooking.config.BusBookingCacheProperties;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.*;
import com.example.busbooking.security.AuthenticatedPrincipal;
import com.example.busbooking.security.UserIdentityCache;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

public class RedisReadCacheAdapter implements ReadCachePort, UserIdentityCache {
    private static final Logger log = LoggerFactory.getLogger(RedisReadCacheAdapter.class);
    private static final String LOCATIONS_VER_KEY = "busbooking:cache:ver:locations";
    private static final String TRIPS_SEARCH_VER_KEY = "busbooking:cache:ver:trips:search";
    private static final String TRIPS_DETAIL_VER_KEY = "busbooking:cache:ver:trips:detail";
    private static final String USER_KEY_PREFIX = "busbooking:cache:user:";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final BusBookingCacheProperties properties;
    private final MeterRegistry meters;

    public RedisReadCacheAdapter(StringRedisTemplate redis,
                                 ObjectMapper json,
                                 BusBookingCacheProperties properties,
                                 MeterRegistry meters) {
        this.redis = redis;
        this.json = json;
        this.properties = properties;
        this.meters = meters != null ? meters : new SimpleMeterRegistry();
    }

    @Override
    public Optional<List<Location>> getLocations(String normalizedQuery) {
        return readValue("locations", locationsListKey(normalizedQuery), CachedLocationList.class)
                .map(cached -> cached.items().stream().map(CachedLocation::toDomain).toList());
    }

    @Override
    public void putLocations(String normalizedQuery, List<Location> locations) {
        if (locations == null) {
            return;
        }
        writeValue("locations", locationsListKey(normalizedQuery),
                new CachedLocationList(locations.stream().map(CachedLocation::from).toList()),
                Duration.ofSeconds(properties.getLocationsTtlSeconds()));
    }

    @Override
    public Optional<PageResult<Location>> getLocationsPage(String normalizedQuery, PageRequestSpec page) {
        return readValue("locations", locationsPageKey(normalizedQuery, page), CachedLocationPage.class)
                .map(cached -> new PageResult<>(
                        cached.items().stream().map(CachedLocation::toDomain).toList(),
                        cached.totalElements(), cached.page(), cached.size()));
    }

    @Override
    public void putLocationsPage(String normalizedQuery, PageRequestSpec page, PageResult<Location> result) {
        if (result == null) {
            return;
        }
        writeValue("locations", locationsPageKey(normalizedQuery, page),
                new CachedLocationPage(
                        result.items().stream().map(CachedLocation::from).toList(),
                        result.totalElements(), result.page(), result.size()),
                Duration.ofSeconds(properties.getLocationsTtlSeconds()));
    }

    @Override
    public Optional<List<Trip>> getTripSearch(Long originId, Long destinationId, LocalDate departureDate) {
        return readValue("trips_search", tripSearchKey(originId, destinationId, departureDate), CachedTripList.class)
                .map(cached -> cached.items().stream().map(CachedTrip::toDomain).toList());
    }

    @Override
    public void putTripSearch(Long originId, Long destinationId, LocalDate departureDate, List<Trip> trips) {
        if (trips == null) {
            return;
        }
        writeValue("trips_search", tripSearchKey(originId, destinationId, departureDate),
                new CachedTripList(trips.stream().map(CachedTrip::from).toList()),
                Duration.ofSeconds(properties.getTripsSearchTtlSeconds()));
    }

    @Override
    public Optional<PageResult<Trip>> getTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page) {
        return readValue("trips_search", tripSearchPageKey(originId, destinationId, departureDate, page), CachedTripPage.class)
                .map(cached -> new PageResult<>(
                        cached.items().stream().map(CachedTrip::toDomain).toList(),
                        cached.totalElements(), cached.page(), cached.size()));
    }

    @Override
    public void putTripSearchPage(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page, PageResult<Trip> result) {
        if (result == null) {
            return;
        }
        writeValue("trips_search", tripSearchPageKey(originId, destinationId, departureDate, page),
                new CachedTripPage(
                        result.items().stream().map(CachedTrip::from).toList(),
                        result.totalElements(), result.page(), result.size()),
                Duration.ofSeconds(properties.getTripsSearchTtlSeconds()));
    }

    @Override
    public Optional<Trip> getTripDetail(Long tripId) {
        if (tripId == null) {
            return Optional.empty();
        }
        return readValue("trip_detail", tripDetailKey(tripId), CachedTrip.class)
                .map(CachedTrip::toDomain);
    }

    @Override
    public void putTripDetail(Long tripId, Trip trip) {
        if (tripId == null || trip == null) {
            return;
        }
        writeValue("trip_detail", tripDetailKey(tripId), CachedTrip.from(trip),
                Duration.ofSeconds(properties.getTripDetailTtlSeconds()));
    }

    @Override
    public void evictAllLocations() {
        bumpVersion(LOCATIONS_VER_KEY);
    }

    @Override
    public void evictTripDetail(Long tripId) {
        try {
            if (tripId != null) {
                String key = tripDetailKey(tripId);
                if (key != null) {
                    redis.delete(key);
                }
            }
            bumpVersion(TRIPS_SEARCH_VER_KEY);
        } catch (Exception ex) {
            log.warn("Failed to evict trip detail cache for tripId={}: {}", tripId, ex.getMessage());
        }
    }

    @Override
    public void evictAllTrips() {
        bumpVersion(TRIPS_SEARCH_VER_KEY);
        bumpVersion(TRIPS_DETAIL_VER_KEY);
    }

    @Override
    public Optional<AuthenticatedPrincipal> get(Long userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return readValue("user_identity", USER_KEY_PREFIX + userId, CachedPrincipal.class)
                .map(CachedPrincipal::toPrincipal);
    }

    @Override
    public void put(AuthenticatedPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            return;
        }
        writeValue("user_identity", USER_KEY_PREFIX + principal.userId(),
                CachedPrincipal.from(principal),
                Duration.ofSeconds(properties.getUserIdentityTtlSeconds()));
    }

    @Override
    public void evict(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            redis.delete(USER_KEY_PREFIX + userId);
        } catch (Exception ex) {
            log.warn("Failed to evict user identity cache for userId={}: {}", userId, ex.getMessage());
        }
    }

    private <T> Optional<T> readValue(String cacheName, String key, Class<T> type) {
        if (key == null) {
            return Optional.empty();
        }
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                recordMetric(cacheName, "miss");
                return Optional.empty();
            }
            T value = json.readValue(raw, type);
            recordMetric(cacheName, "hit");
            return Optional.ofNullable(value);
        } catch (Exception ex) {
            recordMetric(cacheName, "error");
            log.warn("Cache read fallback to DB on cache={} error={}", cacheName, ex.getMessage());
            return Optional.empty();
        }
    }

    private void writeValue(String cacheName, String key, Object payload, Duration ttl) {
        if (key == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        try {
            redis.opsForValue().set(key, json.writeValueAsString(payload), ttl);
        } catch (Exception ex) {
            recordMetric(cacheName, "write_error");
            log.warn("Cache write skipped on cache={} error={}", cacheName, ex.getMessage());
        }
    }

    private void bumpVersion(String versionKey) {
        try {
            redis.opsForValue().increment(versionKey);
        } catch (Exception ex) {
            log.warn("Failed to increment cache namespace version {}: {}", versionKey, ex.getMessage());
        }
    }

    private String version(String versionKey) {
        try {
            String current = redis.opsForValue().get(versionKey);
            return current == null || current.isBlank() ? "1" : current;
        } catch (Exception ex) {
            return null;
        }
    }

    private String locationsListKey(String query) {
        String ver = version(LOCATIONS_VER_KEY);
        return ver == null ? null : "busbooking:cache:locations:v" + ver + ":list:" + sha256(query == null ? "" : query);
    }

    private String locationsPageKey(String query, PageRequestSpec page) {
        String ver = version(LOCATIONS_VER_KEY);
        return ver == null ? null : "busbooking:cache:locations:v" + ver + ":page:" + page.page() + ":" + page.size() + ":" + sha256(query == null ? "" : query);
    }

    private String tripSearchKey(Long originId, Long destinationId, LocalDate departureDate) {
        String ver = version(TRIPS_SEARCH_VER_KEY);
        return ver == null ? null : "busbooking:cache:trips:v" + ver + ":search:" + originId + ":" + destinationId + ":" + departureDate;
    }

    private String tripSearchPageKey(Long originId, Long destinationId, LocalDate departureDate, PageRequestSpec page) {
        String ver = version(TRIPS_SEARCH_VER_KEY);
        return ver == null ? null : "busbooking:cache:trips:v" + ver + ":page:" + page.page() + ":" + page.size() + ":" + originId + ":" + destinationId + ":" + departureDate;
    }

    private String tripDetailKey(Long tripId) {
        String ver = version(TRIPS_DETAIL_VER_KEY);
        return ver == null ? null : "busbooking:cache:trips:detail:v" + ver + ":" + tripId;
    }

    private void recordMetric(String cacheName, String result) {
        meters.counter("busbooking.cache.requests", "cache", cacheName, "result", result).increment();
    }

    private static String sha256(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            return Integer.toHexString(input.hashCode());
        }
    }

    record CachedLocation(Long id, String name, String province, String address) {
        static CachedLocation from(Location loc) { return new CachedLocation(loc.id(), loc.name(), loc.province(), loc.address()); }
        Location toDomain() { return new Location(id, name, province, address); }
    }

    record CachedLocationList(List<CachedLocation> items) {}
    record CachedLocationPage(List<CachedLocation> items, long totalElements, int page, int size) {}

    record CachedRouteSummary(String origin, String destination, int estimatedDurationMinutes) {
        static CachedRouteSummary from(RouteSummary r) { return r == null ? null : new CachedRouteSummary(r.origin(), r.destination(), r.estimatedDurationMinutes()); }
        RouteSummary toDomain() { return new RouteSummary(origin, destination, estimatedDurationMinutes); }
    }

    record CachedVehicleSummary(String vehicleType, int seatCapacity, String operatorName) {
        static CachedVehicleSummary from(VehicleSummary v) { return v == null ? null : new CachedVehicleSummary(v.vehicleType(), v.seatCapacity(), v.operatorName()); }
        VehicleSummary toDomain() { return new VehicleSummary(vehicleType, seatCapacity, operatorName); }
    }

    record CachedTrip(Long id, Long routeId, Long vehicleId, LocalDateTime departureTime, LocalDateTime arrivalTime,
                      BigDecimal price, int availableSeats, TripStatus status,
                      CachedRouteSummary route, CachedVehicleSummary vehicle) {
        static CachedTrip from(Trip t) {
            return new CachedTrip(t.getId(), t.getRouteId(), t.getVehicleId(), t.getDepartureTime(), t.getArrivalTime(),
                    t.getPrice(), t.getAvailableSeats(), t.getStatus(),
                    CachedRouteSummary.from(t.getRoute()), CachedVehicleSummary.from(t.getVehicle()));
        }
        Trip toDomain() {
            return new Trip(id, routeId, vehicleId, departureTime, arrivalTime, price, availableSeats, status,
                    route == null ? null : route.toDomain(),
                    vehicle == null ? null : vehicle.toDomain());
        }
    }

    record CachedTripList(List<CachedTrip> items) {}
    record CachedTripPage(List<CachedTrip> items, long totalElements, int page, int size) {}

    record CachedPrincipal(Long userId, String email, RoleName role) {
        static CachedPrincipal from(AuthenticatedPrincipal p) { return new CachedPrincipal(p.userId(), p.email(), p.role()); }
        AuthenticatedPrincipal toPrincipal() { return new AuthenticatedPrincipal(userId, email, role); }
    }
}
