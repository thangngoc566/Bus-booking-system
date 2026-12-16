-- =============================================================================
-- BusBooking Phase 2 Large Representative Benchmark Seed (Member A - Stage 1)
-- =============================================================================
-- Target scale (per docsAI/chiaviec.md):
--   - 20 locations
--   - 10 bus operators
--   - 100 vehicles (80 catalog, 10 clean-booking, 10 low-seat contention)
--   - 50 active directed routes
--   - 1,000 verified USER accounts + 2 verified ADMIN accounts (0 SUPER_ADMIN)
--   - 20,000 trips:
--       * IDs     1..18200: active/mixed catalog with historical bookings
--       * IDs 18201..18500: 300 sold-out SCHEDULED trips (available_seats = 0)
--       * IDs 18501..19500: 1,000 clean SCHEDULED trips (40 seats, 0 bookings)
--                           for Scenario 1 (Baseline POST) & Scenario 4 (Mixed)
--       * IDs 19501..20000: 500 low-seat SCHEDULED trips (250x10 + 250x5 seats)
--                           for Scenario 3 (Last-Seat Contention)
--   - 50,000 bookings (48,500 across catalog trips + 1,500 filling sold-out block)
--
-- Synthetic load-test-only password for all seeded users: LoadTest@2026
-- (BCrypt strength 10 hash verified against BCryptPasswordHasher)
--
-- WARNING:
--   Run ONLY on an isolated benchmark / Kaggle / test PostgreSQL database AFTER
--   Flyway V1-V16 migrations have been applied. NEVER run against dev/production.
-- =============================================================================

BEGIN;

SET LOCAL lock_timeout = '10s';
SET LOCAL statement_timeout = '120s';

-- Clear existing domain tables while keeping Flyway schema history and roles intact.
TRUNCATE TABLE
    public.email_verifications,
    public.bookings,
    public.trips,
    public.routes,
    public.vehicles,
    public.bus_operators,
    public.locations,
    public.users
RESTART IDENTITY CASCADE;

-- -----------------------------------------------------------------------------
-- 1. Locations (20 Vietnamese bus stations; normalized per V12)
-- -----------------------------------------------------------------------------
INSERT INTO public.locations (id, name, province, address) VALUES
    (1,  'Ben xe My Dinh',        'Ha Noi',        '20 Pham Hung, Nam Tu Liem'),
    (2,  'Ben xe Niem Nghia',     'Hai Phong',     '275 Tran Nguyen Han, Le Chan'),
    (3,  'Ben xe Giap Bat',       'Ha Noi',        'Giai Phong, Hoang Mai'),
    (4,  'Ben xe Phia Bac',       'Thanh Hoa',     'Quoc lo 1A, Dong Hai'),
    (5,  'Ben xe Nuoc Ngam',      'Ha Noi',        '1 Ngoc Hoi, Hoang Mai'),
    (6,  'Ben xe Vinh',           'Nghe An',       '77 Le Loi, TP Vinh'),
    (7,  'Ben xe Phia Nam Hue',   'Thua Thien Hue','97 An Duong Vuong, TP Hue'),
    (8,  'Ben xe Trung Tam',      'Da Nang',       'Ton Duc Thang, Lien Chieu'),
    (9,  'Ben xe Quy Nhon',       'Binh Dinh',     '71 Tay Son, TP Quy Nhon'),
    (10, 'Ben xe Phia Nam NT',    'Khanh Hoa',     '58 Duong 23 Thang 10, Nha Trang'),
    (11, 'Ben xe Lien Tinh DL',   'Lam Dong',      '1 To Hien Thanh, Da Lat'),
    (12, 'Ben xe Mien Dong Moi',  'Ho Chi Minh',   '501 Hoang Huu Nam, Thu Duc'),
    (13, 'Ben xe Mien Tay',       'Ho Chi Minh',   '395 Kinh Duong Vuong, Binh Tan'),
    (14, 'Ben xe Can Tho',        'Can Tho',       'Quoc lo 1A, Cai Rang'),
    (15, 'Ben xe Vung Tau',       'Ba Ria Vung Tau','192 Nam Ky Khoi Nghia, Vung Tau'),
    (16, 'Ben xe Buon Ma Thuot',  'Dak Lak',       '71 Nguyen Chi Thanh, BMT'),
    (17, 'Ben xe Sa Pa',          'Lao Cai',       '571 Dien Bien Phu, Sa Pa'),
    (18, 'Ben xe Bai Chay',       'Quang Ninh',    '279 Ha Long, Ha Long'),
    (19, 'Ben xe Ninh Binh',      'Ninh Binh',     '207 Le Dai Hanh, Ninh Binh'),
    (20, 'Ben xe Phan Thiet',     'Binh Thuan',    '1 Tu Van Tu, Phan Thiet');

-- -----------------------------------------------------------------------------
-- 2. Bus Operators (10 active operators; normalized per V13)
-- -----------------------------------------------------------------------------
INSERT INTO public.bus_operators (id, name, address, phone, email, status, created_at)
SELECT
    g AS id,
    'LoadTest Bus Operator ' || lpad(g::text, 2, '0') AS name,
    (g * 10)::text || ' Tran Duy Hung, Ha Noi' AS address,
    '09100000' || lpad(g::text, 2, '0') AS phone,
    'operator' || lpad(g::text, 2, '0') || '@loadtest.local' AS email,
    'ACTIVE' AS status,
    TIMESTAMP '2026-10-01 00:00:00' + (g * INTERVAL '1 hour') AS created_at
FROM generate_series(1, 10) AS g;

-- -----------------------------------------------------------------------------
-- 3. Vehicles (100 active vehicles; normalized plates per V15)
--    IDs  1..20: 20-seat fleet (also used for the 300 sold-out catalog trips)
--    IDs 21..50: 34-seat SLEEPER fleet
--    IDs 51..80: 40-seat SEATER fleet
--    IDs 81..90: 40-seat clean-booking fleet (Scenario 1 & Scenario 4)
--    IDs 91..95: 10-seat contention fleet (Scenario 3)
--    IDs 96..100: 5-seat contention fleet (Scenario 3)
-- -----------------------------------------------------------------------------
INSERT INTO public.vehicles (id, operator_id, license_plate, vehicle_type, seat_capacity, status, created_at)
SELECT
    g AS id,
    ((g - 1) % 10) + 1 AS operator_id,
    CASE
        WHEN g <= 80 THEN '29B' || lpad(g::text, 5, '0')
        WHEN g <= 90 THEN '30A' || lpad(g::text, 5, '0')
        ELSE '51B' || lpad(g::text, 5, '0')
    END AS license_plate,
    CASE
        WHEN g <= 20 THEN 'LIMOUSINE'
        WHEN g <= 50 THEN 'SLEEPER'
        WHEN g <= 90 THEN 'SEATER'
        ELSE 'LIMOUSINE'
    END AS vehicle_type,
    CASE
        WHEN g <= 20 THEN 20
        WHEN g <= 50 THEN 34
        WHEN g <= 90 THEN 40
        WHEN g <= 95 THEN 10
        ELSE 5
    END AS seat_capacity,
    'ACTIVE' AS status,
    TIMESTAMP '2026-10-01 01:00:00' + (g * INTERVAL '5 minutes') AS created_at
FROM generate_series(1, 100) AS g;

-- -----------------------------------------------------------------------------
-- 4. Routes (50 distinct directed origin -> destination pairs per V14)
--    Route 1 = (1 -> 2), Route 2 = (3 -> 4) to match Scenario 2 default filters.
-- -----------------------------------------------------------------------------
WITH route_pairs(id, origin_id, destination_id) AS (
    -- Step +1 (20 pairs, with (1,2) as #1 and (3,4) as #2)
    VALUES
        (1,  1,  2),
        (2,  3,  4),
        (3,  2,  3),
        (4,  4,  5),
        (5,  5,  6),
        (6,  6,  7),
        (7,  7,  8),
        (8,  8,  9),
        (9,  9,  10),
        (10, 10, 11),
        (11, 11, 12),
        (12, 12, 13),
        (13, 13, 14),
        (14, 14, 15),
        (15, 15, 16),
        (16, 16, 17),
        (17, 17, 18),
        (18, 18, 19),
        (19, 19, 20),
        (20, 20, 1)
    UNION ALL
    -- Step +2 (20 pairs: IDs 21..40)
    SELECT
        20 + g AS id,
        g AS origin_id,
        ((g + 1) % 20) + 1 AS destination_id
    FROM generate_series(1, 20) AS g
    UNION ALL
    -- Step +3 (10 pairs: IDs 41..50)
    SELECT
        40 + g AS id,
        g AS origin_id,
        ((g + 2) % 20) + 1 AS destination_id
    FROM generate_series(1, 10) AS g
)
INSERT INTO public.routes (id, origin_id, destination_id, estimated_duration_minutes, status)
SELECT
    id,
    origin_id,
    destination_id,
    120 + ((id * 35) % 480) AS estimated_duration_minutes,
    'ACTIVE' AS status
FROM route_pairs
ORDER BY id;

-- -----------------------------------------------------------------------------
-- 5. Users (1,000 verified USER accounts + 2 verified ADMIN accounts)
--    Synthetic password for all seeded users: LoadTest@2026
-- -----------------------------------------------------------------------------
INSERT INTO public.users (id, full_name, email, password, phone, role_id, status, email_verified, created_at, updated_at)
SELECT
    g AS id,
    'Load Test User ' || lpad(g::text, 4, '0') AS full_name,
    'loaduser' || lpad(g::text, 4, '0') || '@loadtest.local' AS email,
    '$2a$10$X0A8Zqstll89OM9Zc.lbt.Tm18sJP9vdOft4Wc/qi8ude4O26pj1O' AS password,
    '090' || lpad(g::text, 7, '0') AS phone,
    (SELECT id FROM public.roles WHERE name = 'USER') AS role_id,
    'ACTIVE' AS status,
    TRUE AS email_verified,
    TIMESTAMPTZ '2026-10-01 00:00:00+00' + (g * INTERVAL '1 minute') AS created_at,
    TIMESTAMPTZ '2026-10-01 00:00:00+00' + (g * INTERVAL '1 minute') AS updated_at
FROM generate_series(1, 1000) AS g;

INSERT INTO public.users (id, full_name, email, password, phone, role_id, status, email_verified, created_at, updated_at)
SELECT
    1000 + g AS id,
    'Load Test Admin ' || lpad(g::text, 2, '0') AS full_name,
    'loadadmin' || lpad(g::text, 2, '0') || '@loadtest.local' AS email,
    '$2a$10$X0A8Zqstll89OM9Zc.lbt.Tm18sJP9vdOft4Wc/qi8ude4O26pj1O' AS password,
    '09800000' || lpad(g::text, 2, '0') AS phone,
    (SELECT id FROM public.roles WHERE name = 'ADMIN') AS role_id,
    'ACTIVE' AS status,
    TRUE AS email_verified,
    TIMESTAMPTZ '2026-10-01 00:00:00+00' + (g * INTERVAL '1 minute') AS created_at,
    TIMESTAMPTZ '2026-10-01 00:00:00+00' + (g * INTERVAL '1 minute') AS updated_at
FROM generate_series(1, 2) AS g;

-- -----------------------------------------------------------------------------
-- 6. Trips (20,000 total across 3 benchmark partitions)
--    available_seats is initialized to v.seat_capacity and reconciled after
--    bookings are inserted so seat_consistency.sql is guaranteed to pass.
-- -----------------------------------------------------------------------------
WITH trip_specs AS (
    -- Partition A1: 1..18,200 general catalog trips across 50 routes & 60 days
    SELECT
        g AS id,
        ((g - 1) % 50) + 1 AS route_id,
        ((g - 1) % 80) + 1 AS vehicle_id,
        TIMESTAMP '2026-11-01 05:00:00'
            + ((g - 1) % 60) * INTERVAL '1 day'
            + (((g - 1) / 60) % 16) * INTERVAL '1 hour'
            + (((g - 1) * 7) % 60) * INTERVAL '1 minute' AS departure_time,
        (120000 + (((g - 1) * 15000) % 450000))::numeric(12, 2) AS price,
        CASE
            WHEN g = 3 THEN 'CANCELLED'
            WHEN g <= 5 THEN 'SCHEDULED'
            WHEN g % 20 = 0 THEN 'CANCELLED'
            WHEN g % 20 = 1 THEN 'COMPLETED'
            WHEN g % 20 = 2 THEN 'IN_PROGRESS'
            ELSE 'SCHEDULED'
        END AS status
    FROM generate_series(1, 18200) AS g

    UNION ALL

    -- Partition A2: 18,201..18,500 sold-out SCHEDULED trips (20-seat vehicles, filled below)
    SELECT
        g AS id,
        ((g - 1) % 50) + 1 AS route_id,
        ((g - 18201) % 20) + 1 AS vehicle_id,
        TIMESTAMP '2026-11-01 06:00:00'
            + ((g - 18201) % 30) * INTERVAL '1 day'
            + (((g - 18201) / 30) % 12) * INTERVAL '1 hour' AS departure_time,
        (180000 + (((g - 18201) * 10000) % 250000))::numeric(12, 2) AS price,
        'SCHEDULED' AS status
    FROM generate_series(18201, 18500) AS g

    UNION ALL

    -- Partition B: 18,501..19,500 clean SCHEDULED trips (40 seats, 0 bookings)
    -- Dedicated to Scenario 1 (Baseline POST) and Scenario 4 (Mixed Workload)
    SELECT
        g AS id,
        ((g - 18501) % 50) + 1 AS route_id,
        81 + ((g - 18501) % 10) AS vehicle_id,
        TIMESTAMP '2026-12-01 07:00:00'
            + ((g - 18501) % 20) * INTERVAL '1 day'
            + (((g - 18501) / 20) % 15) * INTERVAL '1 hour' AS departure_time,
        (200000 + (((g - 18501) * 10000) % 200000))::numeric(12, 2) AS price,
        'SCHEDULED' AS status
    FROM generate_series(18501, 19500) AS g

    UNION ALL

    -- Partition C: 19,501..20,000 low-seat SCHEDULED trips (10 seats & 5 seats, 0 bookings)
    -- Dedicated to Scenario 3 (Last-Seat Contention & Multi-User)
    SELECT
        g AS id,
        ((g - 19501) % 50) + 1 AS route_id,
        CASE
            WHEN g <= 19750 THEN 91 + ((g - 19501) % 5)
            ELSE 96 + ((g - 19751) % 5)
        END AS vehicle_id,
        TIMESTAMP '2026-12-21 08:00:00'
            + ((g - 19501) % 10) * INTERVAL '1 day'
            + (((g - 19501) / 10) % 12) * INTERVAL '1 hour' AS departure_time,
        (250000 + (((g - 19501) * 10000) % 150000))::numeric(12, 2) AS price,
        'SCHEDULED' AS status
    FROM generate_series(19501, 20000) AS g
)
INSERT INTO public.trips (
    id, route_id, vehicle_id, departure_time, arrival_time,
    price, available_seats, status, created_at
)
SELECT
    s.id,
    s.route_id,
    s.vehicle_id,
    s.departure_time,
    s.departure_time + (r.estimated_duration_minutes * INTERVAL '1 minute') AS arrival_time,
    s.price,
    v.seat_capacity AS available_seats,
    s.status,
    TIMESTAMP '2026-10-15 00:00:00' + (s.id * INTERVAL '1 second') AS created_at
FROM trip_specs s
JOIN public.routes r ON r.id = s.route_id
JOIN public.vehicles v ON v.id = s.vehicle_id
ORDER BY s.id;

-- -----------------------------------------------------------------------------
-- 7. Bookings (50,000 total: 48,500 general history + 1,500 filling sold-out trips)
--    - Each of the 1,000 USER accounts receives exactly 50 bookings.
--    - General trips (1..18,200) receive at most 3 bookings x max 3 seats = 9 <= 20 seats.
--    - Sold-out trips (18,201..18,500) receive exactly 5 CONFIRMED bookings x 4 seats = 20 seats.
--    - Bookings on CANCELLED trips are always CANCELLED (consistent with TripService.cancel).
-- -----------------------------------------------------------------------------
WITH booking_specs AS (
    -- 48,500 historical bookings across catalog trips 1..18,200
    SELECT
        g AS id,
        ((g - 1) % 1000) + 1 AS user_id,
        ((g - 1) % 18200) + 1 AS trip_id,
        ((g - 1) % 3) + 1 AS quantity,
        (g % 6 = 0) AS force_cancelled
    FROM generate_series(1, 48500) AS g

    UNION ALL

    -- 1,500 CONFIRMED bookings filling trips 18,201..18,500 (300 trips x 5 bookings x 4 seats = 20)
    SELECT
        48500 + g AS id,
        ((48500 + g - 1) % 1000) + 1 AS user_id,
        18201 + ((g - 1) / 5) AS trip_id,
        4 AS quantity,
        FALSE AS force_cancelled
    FROM generate_series(1, 1500) AS g
)
INSERT INTO public.bookings (
    id, booking_code, user_id, trip_id, passenger_name, passenger_phone,
    quantity, unit_price, total_amount, status, booked_at
)
SELECT
    bs.id,
    'BK-LOAD-' || lpad(bs.id::text, 10, '0') AS booking_code,
    bs.user_id,
    bs.trip_id,
    'Passenger ' || lpad(bs.user_id::text, 4, '0') AS passenger_name,
    '090' || lpad(bs.user_id::text, 7, '0') AS passenger_phone,
    bs.quantity,
    t.price AS unit_price,
    (t.price * bs.quantity)::numeric(12, 2) AS total_amount,
    CASE
        WHEN t.status = 'CANCELLED' OR bs.force_cancelled THEN 'CANCELLED'
        ELSE 'CONFIRMED'
    END AS status,
    t.departure_time - (((bs.id % 720) + 1) * INTERVAL '1 hour') AS booked_at
FROM booking_specs bs
JOIN public.trips t ON t.id = bs.trip_id
ORDER BY bs.id;

-- -----------------------------------------------------------------------------
-- 8. Reconcile trips.available_seats from CONFIRMED bookings
-- -----------------------------------------------------------------------------
WITH seat_totals AS (
    SELECT
        t.id AS trip_id,
        v.seat_capacity - COALESCE(b.confirmed_seats, 0) AS reconciled_seats
    FROM public.trips t
    JOIN public.vehicles v ON v.id = t.vehicle_id
    LEFT JOIN (
        SELECT trip_id, SUM(quantity) AS confirmed_seats
        FROM public.bookings
        WHERE status = 'CONFIRMED'
        GROUP BY trip_id
    ) b ON b.trip_id = t.id
)
UPDATE public.trips t
SET available_seats = st.reconciled_seats
FROM seat_totals st
WHERE t.id = st.trip_id;

-- -----------------------------------------------------------------------------
-- 9. Synchronize PostgreSQL identity sequences
-- -----------------------------------------------------------------------------
SELECT pg_catalog.setval(pg_get_serial_sequence('public.locations', 'id'),     (SELECT MAX(id) FROM public.locations),     true);
SELECT pg_catalog.setval(pg_get_serial_sequence('public.bus_operators', 'id'), (SELECT MAX(id) FROM public.bus_operators), true);
SELECT pg_catalog.setval(pg_get_serial_sequence('public.vehicles', 'id'),      (SELECT MAX(id) FROM public.vehicles),      true);
SELECT pg_catalog.setval(pg_get_serial_sequence('public.routes', 'id'),        (SELECT MAX(id) FROM public.routes),        true);
SELECT pg_catalog.setval(pg_get_serial_sequence('public.users', 'id'),         (SELECT MAX(id) FROM public.users),         true);
SELECT pg_catalog.setval(pg_get_serial_sequence('public.trips', 'id'),         (SELECT MAX(id) FROM public.trips),         true);
SELECT pg_catalog.setval(pg_get_serial_sequence('public.bookings', 'id'),      (SELECT MAX(id) FROM public.bookings),      true);

-- -----------------------------------------------------------------------------
-- 10. Built-in integrity & seat-balance verification gate
-- -----------------------------------------------------------------------------
DO $verify$
DECLARE
    v_user_count BIGINT;
    v_route_count BIGINT;
    v_trip_count BIGINT;
    v_booking_count BIGINT;
    v_sold_out_count BIGINT;
    v_inconsistent_trips BIGINT;
BEGIN
    SELECT COUNT(*) INTO v_user_count
    FROM public.users u JOIN public.roles r ON r.id = u.role_id
    WHERE r.name = 'USER';

    SELECT COUNT(*) INTO v_route_count FROM public.routes;
    SELECT COUNT(*) INTO v_trip_count FROM public.trips;
    SELECT COUNT(*) INTO v_booking_count FROM public.bookings;
    SELECT COUNT(*) INTO v_sold_out_count
    FROM public.trips WHERE status = 'SCHEDULED' AND available_seats = 0;

    SELECT COUNT(*) INTO v_inconsistent_trips
    FROM public.trips t
    JOIN public.vehicles v ON v.id = t.vehicle_id
    LEFT JOIN (
        SELECT trip_id, COALESCE(SUM(quantity), 0) AS confirmed_seats
        FROM public.bookings
        WHERE status = 'CONFIRMED'
        GROUP BY trip_id
    ) b ON b.trip_id = t.id
    WHERE t.available_seats < 0
       OR t.available_seats + COALESCE(b.confirmed_seats, 0) <> v.seat_capacity;

    IF v_user_count <> 1000 THEN
        RAISE EXCEPTION 'Expected 1000 USER accounts, found %', v_user_count;
    END IF;
    IF v_route_count <> 50 THEN
        RAISE EXCEPTION 'Expected 50 routes, found %', v_route_count;
    END IF;
    IF v_trip_count <> 20000 THEN
        RAISE EXCEPTION 'Expected 20000 trips, found %', v_trip_count;
    END IF;
    IF v_booking_count <> 50000 THEN
        RAISE EXCEPTION 'Expected 50000 bookings, found %', v_booking_count;
    END IF;
    IF v_sold_out_count <> 300 THEN
        RAISE EXCEPTION 'Expected 300 sold-out SCHEDULED trips, found %', v_sold_out_count;
    END IF;
    IF v_inconsistent_trips <> 0 THEN
        RAISE EXCEPTION 'Seat consistency gate failed: % trips have incorrect seat balance', v_inconsistent_trips;
    END IF;
END;
$verify$;

COMMIT;

-- Refresh PostgreSQL planner statistics immediately after bulk load.
ANALYZE;
