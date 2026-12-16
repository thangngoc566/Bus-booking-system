package com.example.busbooking.integration;

import com.example.busbooking.security.JwtService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase2DbTuningAndLockTimeoutIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired Environment environment;
    @Autowired JwtService jwt;

    private String suffix;
    private Long originId;
    private Long destinationId;
    private Long operatorId;
    private Long vehicleId;
    private Long routeId;
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        originId = insertLocation("LockOrigin " + suffix);
        destinationId = insertLocation("LockDest " + suffix);
        routeId = jdbc.queryForObject("""
                INSERT INTO routes (origin_id, destination_id, estimated_duration_minutes, status)
                VALUES (?, ?, 120, 'ACTIVE') RETURNING id
                """, Long.class, originId, destinationId);
        operatorId = jdbc.queryForObject("""
                INSERT INTO bus_operators (name, address, phone, email, status)
                VALUES (?, 'Test address', '0912345679', ?, 'ACTIVE') RETURNING id
                """, Long.class, "LockOp " + suffix, "lockop_" + suffix + "@example.com");
        vehicleId = jdbc.queryForObject("""
                INSERT INTO vehicles (operator_id, license_plate, vehicle_type, seat_capacity, status)
                VALUES (?, ?, 'SLEEPER', 10, 'ACTIVE') RETURNING id
                """, Long.class, operatorId, ("LK" + suffix).toUpperCase());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM bookings WHERE trip_id IN (SELECT id FROM trips WHERE route_id = ?)", routeId);
        jdbc.update("DELETE FROM trips WHERE route_id = ?", routeId);
        jdbc.update("DELETE FROM vehicles WHERE id = ?", vehicleId);
        jdbc.update("DELETE FROM bus_operators WHERE id = ?", operatorId);
        jdbc.update("DELETE FROM routes WHERE id = ?", routeId);
        jdbc.update("DELETE FROM locations WHERE id IN (?, ?)", originId, destinationId);
        for (Long uid : createdUsers) {
            jdbc.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUsers.clear();
    }

    @Test
    void osivIsDisabledAndHikariPoolAndPostgresLockTimeoutAreActive() {
        assertThat(environment.getProperty("spring.jpa.open-in-view", Boolean.class)).isFalse();

        assertThat(dataSource).isInstanceOf(HikariDataSource.class);
        HikariDataSource hikari = (HikariDataSource) dataSource;
        assertThat(hikari.getMaximumPoolSize()).isEqualTo(12);
        assertThat(hikari.getMinimumIdle()).isEqualTo(4);
        assertThat(hikari.getConnectionTimeout()).isEqualTo(5000L);

        String lockTimeout = jdbc.queryForObject("SELECT current_setting('lock_timeout')", String.class);
        String timezone = jdbc.queryForObject("SHOW TIME ZONE", String.class);
        assertThat(lockTimeout).isEqualTo("3s");
        assertThat(timezone).isEqualTo("Asia/Ho_Chi_Minh");
    }

    @Test
    void bookingReturns503LockTimeoutGracefullyWhenTripRowRemainsLocked() throws Exception {
        Long userId = insertUser("lock_u_" + suffix);
        Long tripId = insertTrip(LocalDateTime.of(2026, 12, 1, 9, 0), 10);
        String body = """
                {"tripId":%d,"passengerName":"Locked User","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);

        CountDownLatch lockAcquired = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        ExecutorService holder = Executors.newSingleThreadExecutor();
        try {
            Future<?> lockTask = holder.submit(() -> {
                try (Connection conn = dataSource.getConnection()) {
                    conn.setAutoCommit(false);
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT id FROM trips WHERE id = ? FOR UPDATE")) {
                        ps.setLong(1, tripId);
                        try (ResultSet rs = ps.executeQuery()) {
                            assertThat(rs.next()).isTrue();
                        }
                    }
                    lockAcquired.countDown();
                    releaseLock.await(15, TimeUnit.SECONDS);
                    conn.rollback();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });

            assertThat(lockAcquired.await(10, TimeUnit.SECONDS)).isTrue();
            long startMs = System.currentTimeMillis();
            try {
                mvc.perform(post("/api/bookings")
                                .header("Authorization", "Bearer " + jwt.issue(userId).value())
                                .contentType(APPLICATION_JSON)
                                .content(body))
                        .andExpect(status().isServiceUnavailable())
                        .andExpect(header().string("Retry-After", "1"))
                        .andExpect(jsonPath("$.error").value("LOCK_TIMEOUT"));
            } finally {
                releaseLock.countDown();
            }
            long elapsedMs = System.currentTimeMillis() - startMs;
            lockTask.get(10, TimeUnit.SECONDS);

            assertThat(elapsedMs).isBetween(2500L, 6500L);
            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isEqualTo(10);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE trip_id = ?", Long.class, tripId))
                    .isZero();
        } finally {
            releaseLock.countDown();
            holder.shutdownNow();
        }
    }

    @Test
    @Tag("concurrency")
    void fiftyDistinctUsersCompetingForTenSeatsUnderTunedPoolNeverOversell() throws Exception {
        Long tripId = insertTrip(LocalDateTime.of(2026, 12, 2, 9, 0), 10);
        int competitors = 50;
        List<String> tokens = new ArrayList<>(competitors);
        for (int i = 0; i < competitors; i++) {
            Long uid = insertUser("pool50_" + i + "_" + suffix);
            tokens.add("Bearer " + jwt.issue(uid).value());
        }

        String body = """
                {"tripId":%d,"passengerName":"Contender50","passengerPhone":"0901234567","quantity":1}
                """.formatted(tripId);

        CountDownLatch ready = new CountDownLatch(competitors);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(competitors);
        try {
            List<Future<Integer>> futures = new ArrayList<>(competitors);
            for (int i = 0; i < competitors; i++) {
                final String token = tokens.get(i);
                Callable<Integer> call = () -> {
                    ready.countDown();
                    start.await(15, TimeUnit.SECONDS);
                    return mvc.perform(post("/api/bookings")
                                    .header("Authorization", token)
                                    .contentType(APPLICATION_JSON)
                                    .content(body))
                            .andReturn().getResponse().getStatus();
                };
                futures.add(pool.submit(call));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> statuses = new ArrayList<>(competitors);
            for (Future<Integer> f : futures) {
                statuses.add(f.get(30, TimeUnit.SECONDS));
            }

            var grouped = statuses.stream().collect(Collectors.groupingBy(s -> s, Collectors.counting()));
            assertThat(grouped.getOrDefault(201, 0L)).isEqualTo(10L);
            assertThat(grouped.getOrDefault(409, 0L)).isEqualTo(40L);
            assertThat(grouped.getOrDefault(500, 0L)).isZero();
            assertThat(grouped.getOrDefault(503, 0L)).isZero();

            assertThat(jdbc.queryForObject("SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId))
                    .isZero();
            Integer inconsistent = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM trips t
                    JOIN vehicles v ON v.id = t.vehicle_id
                    LEFT JOIN (
                        SELECT trip_id, COALESCE(SUM(quantity), 0) AS confirmed_seats
                        FROM bookings
                        WHERE status = 'CONFIRMED'
                        GROUP BY trip_id
                    ) b ON b.trip_id = t.id
                    WHERE t.id = ?
                      AND (t.available_seats < 0 OR t.available_seats + COALESCE(b.confirmed_seats, 0) <> v.seat_capacity)
                    """, Integer.class, tripId);
            assertThat(inconsistent).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    private Long insertUser(String prefix) {
        Long id = jdbc.queryForObject("""
                INSERT INTO users (full_name, email, password, phone, role_id, status, email_verified)
                VALUES (?, ?, 'test-hash', '0901234567',
                        (SELECT id FROM roles WHERE name = 'USER'), 'ACTIVE', TRUE) RETURNING id
                """, Long.class, prefix, prefix + "@p2s3.local");
        createdUsers.add(id);
        return id;
    }

    private Long insertLocation(String name) {
        return jdbc.queryForObject("""
                INSERT INTO locations (name, province, address)
                VALUES (?, 'Test Province', ?) RETURNING id
                """, Long.class, name, name + " address");
    }

    private Long insertTrip(LocalDateTime departure, int availableSeats) {
        return jdbc.queryForObject("""
                INSERT INTO trips (route_id, vehicle_id, departure_time, arrival_time, price, available_seats, status)
                VALUES (?, ?, ?, ?, 180000.00, ?, 'SCHEDULED') RETURNING id
                """, Long.class, routeId, vehicleId, departure, departure.plusHours(2), availableSeats);
    }
}

