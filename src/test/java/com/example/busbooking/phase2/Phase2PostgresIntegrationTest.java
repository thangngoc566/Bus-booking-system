package com.example.busbooking.phase2;

import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.exception.IdempotencyConflictException;
import com.example.busbooking.domain.exception.InsufficientSeatsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class Phase2PostgresIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BookingService bookingService;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void cleanUpTestRows() {
        jdbc.update("DELETE FROM bookings WHERE passenger_name LIKE 'Phase2IT%'");
        jdbc.update("DELETE FROM trips WHERE id IN (SELECT t.id FROM trips t JOIN vehicles v ON t.vehicle_id = v.id WHERE v.license_plate = 'P2IT-BUS')");
        jdbc.update("DELETE FROM routes WHERE origin_id IN (SELECT id FROM locations WHERE name LIKE 'P2IT-%')");
        jdbc.update("DELETE FROM vehicles WHERE license_plate = 'P2IT-BUS'");
        jdbc.update("DELETE FROM bus_operators WHERE email = 'p2it-op@example.com'");
        jdbc.update("DELETE FROM locations WHERE name LIKE 'P2IT-%'");
        jdbc.update("DELETE FROM users WHERE email = 'p2it-user@example.com'");
    }

    @Test
    void flywayV18AndPhase2IndexesExistInPostgres() {
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'", String.class);
        assertTrue(indexes.contains("idx_trips_route_departure"));
        assertTrue(indexes.contains("idx_bookings_user_booked_at"));
        assertTrue(indexes.contains("idx_booking_idempotency_expires_at"));
        assertTrue(indexes.contains("uk_booking_idempotency_user_key"));
    }

    @Test
    void actuatorLivenessReadinessAndCorrelationIdHeaderWorkEndToEnd() throws Exception {
        HttpResponse<String> liveness = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/liveness"))
                        .header("X-Correlation-ID", "phase2-it-corr-01")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, liveness.statusCode());
        assertEquals("phase2-it-corr-01", liveness.headers().firstValue("X-Correlation-ID").orElse(null));

        HttpResponse<String> readiness = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/readiness"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, readiness.statusCode());
    }

    @Test
    void idempotencyReplayConflictAndLastSeatContentionMaintainZeroOversell() throws Exception {
        Long userId = insertVerifiedUser("p2it-user@example.com");
        Long tripId = insertTripWithSeats(2);

        var first = bookingService.create(userId, tripId, "Phase2IT User", "0901234567", 1, "p2it-key-1");
        var replay = bookingService.create(userId, tripId, "Phase2IT User", "0901234567", 1, "p2it-key-1");
        assertEquals(first.getId(), replay.getId());

        Integer seatsAfterReplay = jdbc.queryForObject(
                "SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId);
        assertEquals(1, seatsAfterReplay);

        assertThrows(IdempotencyConflictException.class,
                () -> bookingService.create(userId, tripId, "Phase2IT User", "0901234567", 2, "p2it-key-1"));

        // 5 concurrent callers racing for the remaining 1 seat -> exactly 1 wins, 4 fail cleanly
        int threads = 5;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(2, TimeUnit.SECONDS);
                        bookingService.create(userId, tripId, "Phase2IT Racer " + idx, "0901234567", 1);
                        wins.incrementAndGet();
                    } catch (InsufficientSeatsException ex) {
                        conflicts.incrementAndGet();
                    } catch (Exception ex) {
                        fail("Unexpected exception under last-seat contention: " + ex);
                    }
                });
            }
            assertTrue(ready.await(3, TimeUnit.SECONDS));
            start.countDown();
        }

        assertEquals(1, wins.get());
        assertEquals(4, conflicts.get());
        Integer finalSeats = jdbc.queryForObject(
                "SELECT available_seats FROM trips WHERE id = ?", Integer.class, tripId);
        assertEquals(0, finalSeats);

        // Verify optional pagination headers end-to-end on GET /api/trips
        HttpResponse<String> pagedTrips = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/trips?page=0&size=5"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, pagedTrips.statusCode());
        assertTrue(pagedTrips.headers().firstValue("X-Total-Count").isPresent());
        assertEquals("0", pagedTrips.headers().firstValue("X-Page").orElse(null));
        assertEquals("5", pagedTrips.headers().firstValue("X-Size").orElse(null));
    }

    private Long insertVerifiedUser(String email) {
        String hash = new BCryptPasswordEncoder().encode("BenchPass123!");
        return jdbc.queryForObject(
                """
                INSERT INTO users (full_name, email, password, phone, role_id, status, email_verified)
                VALUES ('Phase2 IT', ?, ?, '0901234567', (SELECT id FROM roles WHERE name = 'USER'), 'ACTIVE', true)
                RETURNING id
                """,
                Long.class,
                email,
                hash);
    }

    private Long insertTripWithSeats(int seats) {
        Long originId = jdbc.queryForObject(
                "INSERT INTO locations (name, province, address) VALUES ('P2IT-Origin', 'Ha Noi', 'Addr 1') RETURNING id",
                Long.class);
        Long destId = jdbc.queryForObject(
                "INSERT INTO locations (name, province, address) VALUES ('P2IT-Dest', 'Hai Phong', 'Addr 2') RETURNING id",
                Long.class);
        Long opId = jdbc.queryForObject(
                "INSERT INTO bus_operators (name, address, phone, email, status) VALUES ('P2IT Op', 'HN', '0901112222', 'p2it-op@example.com', 'ACTIVE') RETURNING id",
                Long.class);
        Long vehId = jdbc.queryForObject(
                "INSERT INTO vehicles (operator_id, license_plate, vehicle_type, seat_capacity, status) VALUES (?, 'P2IT-BUS', 'BUS', ?, 'ACTIVE') RETURNING id",
                Long.class, opId, seats);
        Long routeId = jdbc.queryForObject(
                "INSERT INTO routes (origin_id, destination_id, estimated_duration_minutes, status) VALUES (?, ?, 120, 'ACTIVE') RETURNING id",
                Long.class, originId, destId);
        return jdbc.queryForObject(
                """
                INSERT INTO trips (route_id, vehicle_id, departure_time, arrival_time, price, available_seats, status)
                VALUES (?, ?, '2027-08-01 08:00:00+00', '2027-08-01 10:00:00+00', 180000.00, ?, 'SCHEDULED')
                RETURNING id
                """,
                Long.class, routeId, vehId, seats);
    }
}
