-- =============================================================================
-- BusBooking Phase 2 Post-V17/V18 Query Diagnostics (Member A - Stage 2)
-- =============================================================================
-- Purpose:
--   Measure EXPLAIN (ANALYZE, BUFFERS) on load-tests/datasets/busbooking_seed_large.sql
--   AFTER applying V17 indexes, V18 idempotency index, JPA Specification dynamic
--   predicates (no :skipX), and SQL LIMIT/OFFSET pagination.
-- =============================================================================

\timing on
\pset pager off

\echo '========================================================================='
\echo '0. INDEX INVENTORY AFTER V17 + V18'
\echo '========================================================================='
SELECT tablename, indexname, indexdef
FROM pg_indexes
WHERE schemaname = 'public'
ORDER BY tablename, indexname;

\echo '========================================================================='
\echo '1A. GET /api/trips (Specification: origin=1, dest=2, date=2026-11-01, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT t.id, t.route_id, t.vehicle_id, t.departure_time, t.arrival_time,
       t.price, t.available_seats, t.status,
       r.estimated_duration_minutes, o.name AS origin_name, d.name AS dest_name,
       v.vehicle_type, v.seat_capacity, op.name AS operator_name
FROM public.trips t
JOIN public.routes r ON r.id = t.route_id
JOIN public.locations o ON o.id = r.origin_id
JOIN public.locations d ON d.id = r.destination_id
JOIN public.vehicles v ON v.id = t.vehicle_id
JOIN public.bus_operators op ON op.id = v.operator_id
WHERE t.status = 'SCHEDULED'
  AND t.available_seats > 0
  AND r.origin_id = 1
  AND r.destination_id = 2
  AND t.departure_time >= TIMESTAMP '2026-11-01 00:00:00'
  AND t.departure_time <  TIMESTAMP '2026-11-02 00:00:00'
ORDER BY t.departure_time ASC, t.id ASC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '1B. GET /api/trips (Specification: origin=1, dest=2, no date, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT t.id, t.route_id, t.vehicle_id, t.departure_time, t.arrival_time,
       t.price, t.available_seats, t.status,
       r.estimated_duration_minutes, o.name AS origin_name, d.name AS dest_name,
       v.vehicle_type, v.seat_capacity, op.name AS operator_name
FROM public.trips t
JOIN public.routes r ON r.id = t.route_id
JOIN public.locations o ON o.id = r.origin_id
JOIN public.locations d ON d.id = r.destination_id
JOIN public.vehicles v ON v.id = t.vehicle_id
JOIN public.bus_operators op ON op.id = v.operator_id
WHERE t.status = 'SCHEDULED'
  AND t.available_seats > 0
  AND r.origin_id = 1
  AND r.destination_id = 2
ORDER BY t.departure_time ASC, t.id ASC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '1C. GET /api/trips (Specification: unfiltered bookable trips, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT t.id, t.route_id, t.vehicle_id, t.departure_time, t.arrival_time,
       t.price, t.available_seats, t.status,
       r.estimated_duration_minutes, o.name AS origin_name, d.name AS dest_name,
       v.vehicle_type, v.seat_capacity, op.name AS operator_name
FROM public.trips t
JOIN public.routes r ON r.id = t.route_id
JOIN public.locations o ON o.id = r.origin_id
JOIN public.locations d ON d.id = r.destination_id
JOIN public.vehicles v ON v.id = t.vehicle_id
JOIN public.bus_operators op ON op.id = v.operator_id
WHERE t.status = 'SCHEDULED'
  AND t.available_seats > 0
ORDER BY t.departure_time ASC, t.id ASC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '2A. GET /api/admin/trips (Specification: route=1, status=SCHEDULED, date, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT t.id, t.route_id, t.vehicle_id, t.departure_time, t.arrival_time,
       t.price, t.available_seats, t.status
FROM public.trips t
JOIN public.routes r ON r.id = t.route_id
JOIN public.locations o ON o.id = r.origin_id
JOIN public.locations d ON d.id = r.destination_id
JOIN public.vehicles v ON v.id = t.vehicle_id
JOIN public.bus_operators op ON op.id = v.operator_id
WHERE t.route_id = 1
  AND t.status = 'SCHEDULED'
  AND t.departure_time >= TIMESTAMP '2026-11-01 00:00:00'
  AND t.departure_time <  TIMESTAMP '2026-11-02 00:00:00'
ORDER BY t.departure_time ASC, t.id ASC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '2B. GET /api/admin/trips (Specification: status=SCHEDULED only, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT t.id, t.route_id, t.vehicle_id, t.departure_time, t.arrival_time,
       t.price, t.available_seats, t.status
FROM public.trips t
JOIN public.routes r ON r.id = t.route_id
JOIN public.locations o ON o.id = r.origin_id
JOIN public.locations d ON d.id = r.destination_id
JOIN public.vehicles v ON v.id = t.vehicle_id
JOIN public.bus_operators op ON op.id = v.operator_id
WHERE t.status = 'SCHEDULED'
ORDER BY t.departure_time ASC, t.id ASC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '3. GET /api/users/me/bookings (user_id=42, ORDER BY booked_at DESC, id DESC, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT b.*
FROM public.bookings b
WHERE b.user_id = 42
ORDER BY b.booked_at DESC, b.id DESC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '4. GET /api/admin/bookings (Specification: trip_id=100, status=CONFIRMED, LIMIT 20)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT b.*
FROM public.bookings b
WHERE b.trip_id = 100
  AND b.status = 'CONFIRMED'
ORDER BY b.booked_at DESC, b.id DESC
LIMIT 20 OFFSET 0;

\echo '========================================================================='
\echo '5. BookingRepository.countConfirmedSeats (trip_id=100, status=CONFIRMED)'
\echo '========================================================================='
EXPLAIN (ANALYZE, BUFFERS)
SELECT COALESCE(SUM(b.quantity), 0)
FROM public.bookings b
WHERE b.trip_id = 100
  AND b.status = 'CONFIRMED';

\echo '========================================================================='
\echo '6. POST /api/bookings Atomic Conditional UPDATE + Idempotency Lookup (Rollback-safe)'
\echo '========================================================================='
BEGIN;

EXPLAIN (ANALYZE, BUFFERS)
SELECT b.*
FROM public.bookings b
WHERE b.user_id = 42
  AND b.idempotency_key = 'sample-idem-key';

EXPLAIN (ANALYZE, BUFFERS)
UPDATE public.trips
SET available_seats = available_seats - 1
WHERE id = 18501
  AND status = 'SCHEDULED'
  AND available_seats >= 1
RETURNING price;

ROLLBACK;
