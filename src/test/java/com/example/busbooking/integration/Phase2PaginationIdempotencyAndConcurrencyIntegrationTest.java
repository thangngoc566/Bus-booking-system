package com.example.busbooking.integration;

import com.example.busbooking.api.controller.BookingController;
import com.example.busbooking.api.dto.booking.BookingResponse;
import com.example.busbooking.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase2PaginationIdempotencyAndConcurrencyIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;

    private String suffix;
    private Long user1;
    private Long user2;
    private Long admin;
    private Long originId;
    private Long destinationId;
    private Long operatorId;
    private Long vehicleId;
    private Long routeId;
    private final List<Long> extraUserIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        user1 = insertUser("USER", "p2_u1_" + suffix);
        user2 = insertUser("USER", "p2_u2_" + suffix);
        admin = insertUser("ADMIN", "p2_ad_" + suffix);
        originId = insertLocation("Origin " + suffix);
        destinationId = insertLocation("Dest " + suffix);
        routeId = jdbc.queryForObject("""
                INSERT INTO routes (origin_id, destination_id, estimated_duration_minutes, status)
                VALUES (?, ?, 150, 'ACTIVE') RETURNING id
                """, Long.class, originId, destinationId);
        operatorId = jdbc.queryForObject("""
                INSERT INTO bus_operators (name, address, phone, email, status)
                VALUES (?, 'Test address', '0912345678', ?, 'ACTIVE') RETURNING id
                """, Long.class, "Op " + suffix, "op_" + suffix + "@example.com");
        vehicleId = jdbc.queryForObject("""
                INSERT INTO vehicles (operator_id, license_plate, vehicle_type, seat_capacity, status)
                VALUES (?, ?, 'SLEEPER', 10, 'ACTIVE') RETURNING id
                """, Long.class, operatorId, ("P2" + suffix).toUpperCase());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM bookings WHERE trip_id IN (SELECT id FROM trips WHERE route_id = ?)", routeId);
        jdbc.update("DELETE FROM trips WHERE route_id = ?", routeId);
        jdbc.update("DELETE FROM vehicles WHERE id = ?", vehicleId);
        jdbc.update("DELETE FROM bus_operators WHERE id = ?", operatorId);
        jdbc.update("DELETE FROM routes WHERE id = ?", routeId);
        jdbc.update("DELETE FROM locations WHERE id IN (?, ?)", originId, destinationId);
        List<Long> allUsers = new ArrayList<>(extraUserIds);
        allUsers.addAll(List.of(user1, user2, admin));
        for (Long id : allUsers) {
            jdbc.update("DELETE FROM users WHERE id = ?", id);
        }
        extraUserIds.clear();
    }

    @Test
    void migrationsV17AndV18CreateExpectedIndexes() {
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'", String.class);
        assertThat(indexes).contains(
                "idx_routes_destination_id",
                "idx_trips_route_id",
                "idx_vehicles_operator_id",
                "idx_trips_vehicle_id",
                "idx_trips_route_departure_id",
                "idx_trips_status_departure_id",
                "idx_bookings_user_booked_at_id",
                "idx_bookings_trip_status",
                "uk_bookings_user_idempotency_key"
        );
    }

    @Test
    void publicTripSearchFiltersBookableTripsOnlyAndPaginatesCleanly() throws Exception {
        Long t1 = insertTrip(LocalDateTime.of(2026, 11, 10, 8, 0), 5, "SCHEDULED");
        Long t2 = insertTrip(LocalDateTime.of(2026, 11, 10, 9, 0), 5, "SCHEDULED");
        Long t3 = insertTrip(LocalDateTime.of(2026, 11, 10, 10, 0), 5, "SCHEDULED");
        Long soldOut = insertTrip(LocalDateTime.of(2026, 11, 10, 11, 0), 0, "SCHEDULED");
        Long cancelled = insertTrip(LocalDateTime.of(2026, 11, 10, 12, 0), 5, "CANCELLED");
        insertTrip(LocalDateTime.of(2026, 11, 10, 13, 0), 5, "COMPLETED");

        // Public search sees only the 3 SCHEDULED trips with available_seats > 0
        mvc.perform(get("/api/trips")
                        .param("originId", originId.toString())
                        .param("destinationId", destinationId.toString())
                        .param("departureDate", "2026-11-10")
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(t1))
                .andExpect(jsonPath("$.items[1].id").value(t2))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.hasPrevious").value(false));

        mvc.perform(get("/api/trips")
                        .param("originId", originId.toString())
                        .param("destinationId", destinationId.toString())
                        .param("departureDate", "2026-11-10")
                        .param("page", "1")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(t3))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.hasPrevious").value(true));

        // Detail endpoint and admin endpoint still return CANCELLED & sold-out trips
        mvc.perform(get("/api/trips/" + cancelled))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(get("/api/trips/" + soldOut))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableSeats").value(0));
        mvc.perform(get("/api/admin/trips")
                        .header("Authorization", bearer(admin))
                        .param("routeId", routeId.toString())
                        .param("page", "0")
                        .param("size", "4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.totalElements").value(6))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));

        // Boundary validation rejects invalid page / size > 100
        mvc.perform(get("/api/trips").param("page", "-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/trips").param("size", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/trips").param("size", "101")).andExpect(status().isBadRequest());
    }

    @Test
    void bookingHistoryAndAdminBookingListSupportPagination() throws Exception {
        Long tripId = insertTrip(LocalDateTime.of(2026, 11, 15, 8, 0), 10, "SCHEDULED");
        for (int i = 0; i < 3; i++) {
            String body = """
                    {"tripId":%d,"passengerName":"Passenger %d","passengerPhone":"0901234567","quantity":1}
                    """.formatted(tripId, i);
            mvc.perform(post("/api/bookings")
                            .header("Authorization", bearer(user1))
                            .contentType(APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isCreated());
        }

        mvc.perform(get("/api/users/me/bookings")
                        .header("Authorization", bearer(user1))
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));

        mvc.perform(get("/api/admin/bookings")
                        .header("Authorization", bearer(admin))
                        .param("tripId", tripId.toString())
                        .param("page", "1")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.hasPrevious").value(true))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void idempotencyKeyReplaysSameBookingDetectsPayloadConflictAndIsolatesUsers() throws Exception {
        Long tripId = insertTrip(LocalDateTime.of(2026, 11, 20, 8, 0), 10, "SCHEDULED");
        String key = "idem-" + suffix;
        String body = """
                {"tripId":%d,"passengerName":"Nguyen Van A","passengerPhone":"0901234567","quantity":2}
                """.formatted(tripId);

        // First call creates booking and deducts 2 seats (10 -> 8)
        MvcResult first = mvc.perform(post("/api/bookings")
                        .header("Authorization", bearer(user1))
                        .header(BookingController.IDEMPOTENCY_KEY_HEADER, key)
                        .contentType(APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(BookingController.IDEMPOTENCY_REPLAYED_HEADER))
                .andReturn();
        BookingResponse firstBooking = json.readValue(first.getResponse().getContentAsString(), BookingResponse.class);

        // Sequential replay returns identical booking and does NOT deduct seats again
        MvcResult replay = mvc.perform(post("/api/bookings")
                        .header("Authorization", bearer(user1))
                        .header(BookingController.IDEMPOTENCY_KEY_HEADER, key)
                        .contentType(APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(header().string(BookingController.IDEMPOTENCY_REPLAYED_HEADER, "true"))
                .andReturn();
        BookingResponse replayedBooking = json.readValue(replay.getResponse().getContentAsString(), BookingResponse.class);
        assertThat(replayedBooking.id()).isEqualTo(firstBooking.id());
        assertThat(replayedBooking.bookingCode()).isEqualTo(firstBooking.bookingCode());
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(8);

        // Same user + same key + different payload -> 409 IDEMPOTENCY_CONFLICT
        String differentBody = body.replace("\"quantity\":2", "\"quantity\":3");
        mvc.perform(post("/api/bookings")
                        .header("Authorization", bearer(user1))
                        .header(BookingController.IDEMPOTENCY_KEY_HEADER, key)
                        .contentType(APPLICATION_JSON)
                        .content(differentBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(8);

        // Different user + same key -> allowed independently (8 -> 6)
        MvcResult otherUserResult = mvc.perform(post("/api/bookings")
                        .header("Authorization", bearer(user2))
                        .header(BookingController.IDEMPOTENCY_KEY_HEADER, key)
                        .contentType(APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(BookingController.IDEMPOTENCY_REPLAYED_HEADER))
                .andReturn();
        BookingResponse otherBooking = json.readValue(otherUserResult.getResponse().getContentAsString(), BookingResponse.class);
        assertThat(otherBooking.id()).isNotEqualTo(firstBooking.id());
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(6);

        // Blank or overlong key -> 400
        mvc.perform(post("/api/bookings")
                        .header("Authorization", bearer(user1))
                        .header(BookingController.IDEMPOTENCY_KEY_HEADER, "   ")
                        .contentType(APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        // Cancellation still restores seats cleanly and respects vehicle capacity
        mvc.perform(delete("/api/bookings/" + firstBooking.id())
                        .header("Authorization", bearer(user1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId)).isEqualTo(8);
    }

    @Test
    @Tag("concurrency")
    void concurrentDuplicateIdempotencyKeyOnLastSeatCreatesExactlyOneBooking() throws Exception {
        Long tripId = insertTrip(LocalDateTime.of(2026, 11, 21, 8, 0), 1, "SCHEDULED");
        String key = "race-idem-" + suffix;
        String token = bearer(user1);
        String body = """
                {"tripId":%d,"passengerName":"Race User","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);

        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return mvc.perform(post("/api/bookings")
                                    .header("Authorization", token)
                                    .header(BookingController.IDEMPOTENCY_KEY_HEADER, key)
                                    .contentType(APPLICATION_JSON)
                                    .content(body))
                            .andReturn();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            Set<Long> returnedIds = new java.util.HashSet<>();
            for (Future<MvcResult> f : futures) {
                MvcResult res = f.get(20, TimeUnit.SECONDS);
                assertThat(res.getResponse().getStatus()).isEqualTo(201);
                BookingResponse booking = json.readValue(res.getResponse().getContentAsString(), BookingResponse.class);
                returnedIds.add(booking.id());
            }

            assertThat(returnedIds).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE trip_id = ?", Long.class, tripId))
                    .isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Tag("concurrency")
    void twentyDistinctUsersRacingForThreeSeatsNeverOversell() throws Exception {
        Long tripId = insertTrip(LocalDateTime.of(2026, 11, 22, 8, 0), 3, "SCHEDULED");
        // Seed 20 distinct users competing simultaneously
        int competitors = 20;
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < competitors; i++) {
            Long uid = insertUser("USER", "race_" + i + "_" + suffix);
            extraUserIds.add(uid);
            tokens.add(bearer(uid));
        }
        String body = """
                {"tripId":%d,"passengerName":"Contender","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);

        CountDownLatch ready = new CountDownLatch(competitors);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(competitors);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < competitors; i++) {
                final String userToken = tokens.get(i);
                Callable<Integer> task = () -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return mvc.perform(post("/api/bookings")
                                    .header("Authorization", userToken)
                                    .contentType(APPLICATION_JSON)
                                    .content(body))
                            .andReturn().getResponse().getStatus();
                };
                futures.add(pool.submit(task));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(30, TimeUnit.SECONDS));
            }

            var counts = statuses.stream().collect(Collectors.groupingBy(s -> s, Collectors.counting()));
            assertThat(counts.getOrDefault(201, 0L)).isEqualTo(3L);
            assertThat(counts.getOrDefault(409, 0L)).isEqualTo(17L);
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isZero();
            assertThat(jdbc.queryForObject(
                    "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE trip_id = ? AND status = 'CONFIRMED'",
                    Integer.class, tripId)).isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }
    }

    private String bearer(Long uid) {
        return "Bearer " + jwt.issue(uid).value();
    }

    private Long insertUser(String role, String emailPrefix) {
        return jdbc.queryForObject("""
                INSERT INTO users (full_name, email, password, phone, role_id, status, email_verified)
                VALUES (?, ?, 'test-hash', '0901234567',
                        (SELECT id FROM roles WHERE name = ?), 'ACTIVE', TRUE) RETURNING id
                """, Long.class, emailPrefix, emailPrefix + "@p2test.local", role);
    }

    private Long insertLocation(String name) {
        return jdbc.queryForObject("""
                INSERT INTO locations (name, province, address)
                VALUES (?, 'Test Province', ?) RETURNING id
                """, Long.class, name, name + " address");
    }

    private Long insertTrip(LocalDateTime departure, int availableSeats, String status) {
        return jdbc.queryForObject("""
                INSERT INTO trips (route_id, vehicle_id, departure_time, arrival_time, price, available_seats, status)
                VALUES (?, ?, ?, ?, 180000.00, ?, ?) RETURNING id
                """, Long.class, routeId, vehicleId, departure, departure.plusHours(2), availableSeats, status);
    }
}
