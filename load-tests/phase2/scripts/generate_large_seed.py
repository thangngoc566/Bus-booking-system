#!/usr/bin/env python3
"""
Deterministic large dataset generator for Bus Booking System Phase 2 Before/After benchmarks.
Strictly targets V1..V16 PostgreSQL tables so both Phase 1 (Before) and Phase 2 (After)
can execute against the exact same database volume and initial state.

Default scale:
  - 100 locations
  - 20 bus operators
  - 101 vehicles (100 x 40-seat + 1 x 10-seat hot-trip contention vehicle + extra parity vehicles)
  - 50 routes
  - 10,000 base scheduled trips (each with 5 confirmed bookings -> 35 available_seats)
  - 1 hot-trip (id=10001, 10 available_seats) for last-seat contention test
  - 40 write-pool trips (id=10002..10041, 200 seats each? Wait: 40-seat max? Use seat_capacity=45)
  - 50,000 bookings across the 10,000 base trips
  - 50 verified USER accounts (password default hash provided via --bcrypt-hash)
"""

import argparse
from datetime import datetime, timedelta
from pathlib import Path

# Precomputed BCrypt hash for "LoadTestPass123!" (can be overridden via --bcrypt-hash)
DEFAULT_BCRYPT_HASH = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy"

PROVINCES = [
    "Ha Noi", "Hai Phong", "Quang Ninh", "Thanh Hoa", "Nghe An",
    "Da Nang", "Hue", "Khanh Hoa", "Lam Dong", "Ho Chi Minh",
    "Can Tho", "Vung Tau", "Binh Dinh", "Dak Lak", "Ninh Binh",
]


def sql_escape(value: str) -> str:
    return value.replace("'", "''")


def write_large_seed(output_path: Path, bcrypt_hash: str) -> None:
    lines: list[str] = []
    lines.append("-- Deterministic Phase 2 Benchmark Seed (V1..V16 compatible)")
    lines.append("BEGIN;")
    lines.append(
        "TRUNCATE TABLE bookings, trips, routes, vehicles, bus_operators, locations RESTART IDENTITY CASCADE;"
    )
    lines.append("DELETE FROM email_verifications;")
    lines.append("DELETE FROM users WHERE email LIKE 'loaduser%@busbooking.local';")
    lines.append("")

    # 1. Locations (100 rows)
    lines.append("-- 1. Locations (100)")
    loc_values = []
    for i in range(1, 101):
        province = PROVINCES[(i - 1) % len(PROVINCES)]
        name = sql_escape(f"Ben xe {province} {i:03d}")
        addr = sql_escape(f"Khu vuc {i:03d}, {province}")
        loc_values.append(f"({i}, '{name}', '{sql_escape(province)}', '{addr}')")
    lines.append(
        "INSERT INTO locations (id, name, province, address) VALUES\n  "
        + ",\n  ".join(loc_values)
        + ";"
    )
    lines.append("")

    # 2. Operators (20 rows)
    lines.append("-- 2. Bus Operators (20)")
    op_values = []
    for i in range(1, 21):
        op_values.append(
            f"({i}, 'Phase2 Operator {i:02d}', 'Station {i:02d}, Viet Nam', "
            f"'0901{i:06d}', 'op{i:02d}@busbooking.local', 'ACTIVE', '2026-01-01 00:00:00+00')"
        )
    lines.append(
        "INSERT INTO bus_operators (id, name, address, phone, email, status, created_at) VALUES\n  "
        + ",\n  ".join(op_values)
        + ";"
    )
    lines.append("")

    # 3. Vehicles (100 standard 40-seat + 1 hot 10-seat + 40 write-pool 200-seat)
    lines.append("-- 3. Vehicles (141)")
    veh_values = []
    for i in range(1, 101):
        op_id = ((i - 1) % 20) + 1
        veh_values.append(
            f"({i}, {op_id}, '29B-{i:05d}', 'SLEEPER_40', 40, 'ACTIVE', '2026-01-01 00:00:00+00')"
        )
    # Dedicated hot-trip contention vehicle (id=101, 10 seats)
    veh_values.append("(101, 1, '29H-10101', 'LIMOUSINE_10', 10, 'ACTIVE', '2026-01-01 00:00:00+00')")
    # Dedicated write-pool vehicles (id=102..141, 200 seats each for write/mixed throughput)
    for idx in range(102, 142):
        op_id = ((idx - 1) % 20) + 1
        veh_values.append(
            f"({idx}, {op_id}, '29W-{idx:05d}', 'BENCH_BUS', 200, 'ACTIVE', '2026-01-01 00:00:00+00')"
        )
    lines.append(
        "INSERT INTO vehicles (id, operator_id, license_plate, vehicle_type, seat_capacity, status, created_at) VALUES\n  "
        + ",\n  ".join(veh_values)
        + ";"
    )
    lines.append("")

    # 4. Routes (50 distinct origin-destination pairs)
    lines.append("-- 4. Routes (50)")
    route_values = []
    for i in range(1, 51):
        origin_id = i
        dest_id = i + 50
        duration = 90 + (i % 10) * 30
        route_values.append(f"({i}, {origin_id}, {dest_id}, {duration}, 'ACTIVE')")
    lines.append(
        "INSERT INTO routes (id, origin_id, destination_id, estimated_duration_minutes, status) VALUES\n  "
        + ",\n  ".join(route_values)
        + ";"
    )
    lines.append("")

    # 5. Verified USER accounts (50 accounts) + email list comment
    lines.append("-- 5. Verified USER accounts (50)")
    safe_hash = sql_escape(bcrypt_hash)
    user_values = []
    for i in range(1, 51):
        user_values.append(
            f"('Load User {i:02d}', 'loaduser{i:02d}@busbooking.local', '{safe_hash}', "
            f"'0912{i:06d}', (SELECT id FROM roles WHERE name = 'USER'), 'ACTIVE', true)"
        )
    lines.append(
        "INSERT INTO users (full_name, email, password, phone, role_id, status, email_verified) VALUES\n  "
        + ",\n  ".join(user_values)
        + ";"
    )
    lines.append("")

    # 6. Trips (10,000 base trips + 1 hot-trip + 40 write-pool trips = 10,041)
    lines.append("-- 6. Trips (10,041)")
    base_dt = datetime(2027, 1, 1, 6, 0, 0)
    trip_chunks = []
    for i in range(1, 10001):
        route_id = ((i - 1) % 50) + 1
        vehicle_id = ((i - 1) % 100) + 1
        day_offset = (i - 1) // 100
        hour_offset = (i - 1) % 12
        dep = base_dt + timedelta(days=day_offset, hours=hour_offset)
        arr = dep + timedelta(hours=3)
        price = 150000 + ((i - 1) % 8) * 25000
        # 5 confirmed bookings will be seeded on every base trip (40 - 5 = 35 available_seats)
        trip_chunks.append(
            f"({i}, {route_id}, {vehicle_id}, '{dep:%Y-%m-%d %H:%M:%S}+00', "
            f"'{arr:%Y-%m-%d %H:%M:%S}+00', {price}.00, 35, 'SCHEDULED', '2026-01-01 00:00:00+00')"
        )
        if len(trip_chunks) == 1000:
            lines.append(
                "INSERT INTO trips (id, route_id, vehicle_id, departure_time, arrival_time, price, available_seats, status, created_at) VALUES\n  "
                + ",\n  ".join(trip_chunks)
                + ";"
            )
            trip_chunks = []

    # Hot-trip (id=10001, vehicle 101 -> 10 seats) + write-pool trips (10002..10041, 200 seats)
    extra_trips = [
        "(10001, 1, 101, '2027-06-01 08:00:00+00', '2027-06-01 11:00:00+00', 220000.00, 10, 'SCHEDULED', '2026-01-01 00:00:00+00')"
    ]
    for offset in range(40):
        tid = 10002 + offset
        route_id = (offset % 50) + 1
        vehicle_id = 102 + offset
        extra_trips.append(
            f"({tid}, {route_id}, {vehicle_id}, '2027-06-02 {6 + (offset % 12):02d}:00:00+00', "
            f"'2027-06-02 {9 + (offset % 12):02d}:00:00+00', 200000.00, 200, 'SCHEDULED', '2026-01-01 00:00:00+00')"
        )
    lines.append(
        "INSERT INTO trips (id, route_id, vehicle_id, departure_time, arrival_time, price, available_seats, status, created_at) VALUES\n  "
        + ",\n  ".join(extra_trips)
        + ";"
    )
    lines.append("")

    # 7. Bookings (50,000 confirmed rows: 5 per trip 1..10000 so seat balance matches exactly 40 - 5 = 35)
    lines.append("-- 7. Bookings (50,000 rows via set-based SQL preserving exact seat balance)")
    lines.append("""
WITH load_users AS (
    SELECT id, row_number() OVER (ORDER BY id) AS rn
    FROM users
    WHERE email LIKE 'loaduser%@busbooking.local'
),
booking_gen AS (
    SELECT
        t.id AS trip_id,
        t.price AS unit_price,
        g.slot AS slot,
        ((t.id + g.slot - 2) % 50) + 1 AS user_rn
    FROM trips t
    CROSS JOIN generate_series(1, 5) AS g(slot)
    WHERE t.id BETWEEN 1 AND 10000
)
INSERT INTO bookings (user_id, trip_id, passenger_name, passenger_phone, quantity, total_price, status, booked_at)
SELECT
    lu.id,
    bg.trip_id,
    'Seed Passenger ' || bg.trip_id || '-' || bg.slot,
    '090' || lpad(((bg.trip_id * 7 + bg.slot) % 10000000)::text, 7, '0'),
    1,
    bg.unit_price,
    'CONFIRMED',
    TIMESTAMP WITH TIME ZONE '2026-02-01 00:00:00+00' + ((bg.trip_id % 1000) || ' minutes')::interval
FROM booking_gen bg
JOIN load_users lu ON lu.rn = bg.user_rn;
""".strip())
    lines.append("")

    # 8. Reset sequences and run ANALYZE for PostgreSQL planner statistics
    lines.append("-- 8. Sequence Sync & Planner Analyze")
    lines.append("SELECT pg_catalog.setval('public.locations_id_seq', COALESCE((SELECT MAX(id) FROM locations), 1), true);")
    lines.append("SELECT pg_catalog.setval('public.bus_operators_id_seq', COALESCE((SELECT MAX(id) FROM bus_operators), 1), true);")
    lines.append("SELECT pg_catalog.setval('public.vehicles_id_seq', COALESCE((SELECT MAX(id) FROM vehicles), 1), true);")
    lines.append("SELECT pg_catalog.setval('public.routes_id_seq', COALESCE((SELECT MAX(id) FROM routes), 1), true);")
    lines.append("SELECT pg_catalog.setval('public.trips_id_seq', COALESCE((SELECT MAX(id) FROM trips), 1), true);")
    lines.append("SELECT pg_catalog.setval('public.bookings_id_seq', COALESCE((SELECT MAX(id) FROM bookings), 1), true);")
    lines.append("SELECT pg_catalog.setval('public.users_id_seq', COALESCE((SELECT MAX(id) FROM users), 1), true);")
    lines.append("COMMIT;")
    lines.append("ANALYZE;")

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate large deterministic seed SQL for Phase 2 benchmarks")
    parser.add_argument(
        "-o", "--output",
        default="load-tests/phase2/datasets/phase2_large_seed.sql",
        help="Output SQL path",
    )
    parser.add_argument(
        "--bcrypt-hash",
        default=DEFAULT_BCRYPT_HASH,
        help="BCrypt hash for loaduser01..50 password",
    )
    args = parser.parse_args()
    write_large_seed(Path(args.output), args.bcrypt_hash)
    print(f"Generated large seed SQL at {args.output}")


if __name__ == "__main__":
    main()
