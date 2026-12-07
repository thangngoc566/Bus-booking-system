-- 1. Seat balance integrity check (must ALWAYS be 0 mismatches)
SELECT
    COUNT(*) FILTER (
        WHERE t.available_seats <> (v.seat_capacity - COALESCE(b.confirmed_qty, 0))
    ) AS trips_with_incorrect_seat_balance,
    COUNT(*) AS total_trips_checked
FROM trips t
JOIN vehicles v ON v.id = t.vehicle_id
LEFT JOIN (
    SELECT trip_id, SUM(quantity) AS confirmed_qty
    FROM bookings
    WHERE status = 'CONFIRMED'
    GROUP BY trip_id
) b ON b.trip_id = t.id;

-- 2. Hot-trip final seat verification (id=10001 starts with 10 seats -> must finish at 0 seats with 10 confirmed bookings)
SELECT
    t.id AS hot_trip_id,
    t.available_seats,
    v.seat_capacity,
    COALESCE((SELECT SUM(quantity) FROM bookings WHERE trip_id = t.id AND status = 'CONFIRMED'), 0) AS confirmed_seats,
    COALESCE((SELECT COUNT(*) FROM bookings WHERE trip_id = t.id AND status = 'CONFIRMED'), 0) AS confirmed_bookings
FROM trips t
JOIN vehicles v ON v.id = t.vehicle_id
WHERE t.id = 10001;

-- 3. Active Flyway migrations and Phase 2 indexes verification
SELECT version, description, success
FROM flyway_schema_history
ORDER BY installed_rank;

SELECT indexname, tablename
FROM pg_indexes
WHERE schemaname = 'public'
ORDER BY tablename, indexname;

-- 4. EXPLAIN (ANALYZE, BUFFERS) for critical hot queries on large dataset
EXPLAIN (ANALYZE, BUFFERS)
SELECT t.*
FROM trips t
JOIN routes r ON r.id = t.route_id
WHERE r.origin_id = 1
  AND r.destination_id = 51
  AND t.status = 'SCHEDULED'
ORDER BY t.departure_time ASC, t.id ASC
LIMIT 20 OFFSET 0;

EXPLAIN (ANALYZE, BUFFERS)
SELECT *
FROM bookings
WHERE user_id = (SELECT id FROM users WHERE email = 'loaduser01@busbooking.local')
ORDER BY booked_at DESC, id DESC
LIMIT 20 OFFSET 0;
