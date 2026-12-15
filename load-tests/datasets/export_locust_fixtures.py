"""Deterministic Locust fixture exporter matching busbooking_seed_large.sql.

Generates JSON fixture files under load-tests/datasets/fixtures/ so Member C's
Locust scenarios (Scenarios 1-4) can reference valid routes, dates, trip IDs,
clean booking pools, contention pools, and test accounts without querying the DB.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
from pathlib import Path
from typing import Any

DEFAULT_OUTPUT_DIR = Path(__file__).resolve().parent / "fixtures"
SEED_START_DATE = dt.date(2026, 11, 1)


def build_routes() -> list[dict[str, int]]:
    """Returns the exact 50 directed (id, originId, destinationId) routes in busbooking_seed_large.sql."""
    step1_pairs = [
        (1, 2),
        (3, 4),
        (2, 3),
        (4, 5),
        (5, 6),
        (6, 7),
        (7, 8),
        (8, 9),
        (9, 10),
        (10, 11),
        (11, 12),
        (12, 13),
        (13, 14),
        (14, 15),
        (15, 16),
        (16, 17),
        (17, 18),
        (18, 19),
        (19, 20),
        (20, 1),
    ]
    routes: list[dict[str, int]] = []
    for idx, (origin_id, dest_id) in enumerate(step1_pairs, start=1):
        routes.append({"routeId": idx, "originId": origin_id, "destinationId": dest_id})

    for g in range(1, 21):
        routes.append(
            {
                "routeId": 20 + g,
                "originId": g,
                "destinationId": ((g + 1) % 20) + 1,
            }
        )

    for g in range(1, 11):
        routes.append(
            {
                "routeId": 40 + g,
                "originId": g,
                "destinationId": ((g + 2) % 20) + 1,
            }
        )
    return routes


def build_search_filters() -> list[dict[str, Any]]:
    """Builds realistic filtered GET /api/trips query combinations across all 50 routes."""
    routes = build_routes()
    filters: list[dict[str, Any]] = []
    # 50 route-only filters + 50 route+date filters across the seeded 60-day window.
    for route in routes:
        filters.append(
            {
                "originId": route["originId"],
                "destinationId": route["destinationId"],
            }
        )
    for idx, route in enumerate(routes):
        # Partition A1 places route_id = ((g-1)%50)+1 on day offset ((g-1)%60).
        # Choosing day_offset = (idx % 60) matches g = idx + 1 directly.
        departure_date = (SEED_START_DATE + dt.timedelta(days=idx % 60)).isoformat()
        filters.append(
            {
                "originId": route["originId"],
                "destinationId": route["destinationId"],
                "departureDate": departure_date,
            }
        )
    return filters


def build_catalog_trip_ids(count: int = 500) -> list[int]:
    """Returns deterministic SCHEDULED catalog trip IDs for GET /api/trips/{id} hot/warm reads."""
    result: list[int] = []
    for trip_id in range(1, 18201):
        if trip_id == 3:
            continue
        if trip_id > 5 and trip_id % 20 in (0, 1, 2):
            continue
        result.append(trip_id)
        if len(result) >= count:
            break
    return result


def build_clean_booking_trip_ids() -> list[int]:
    """Returns Partition B trip IDs (18501..19500): 1,000 clean 40-seat SCHEDULED trips."""
    return list(range(18501, 19501))


def build_contention_trip_ids() -> dict[str, list[int]]:
    """Returns Partition C trip IDs (19501..20000): 250x10-seat and 250x5-seat trips."""
    return {
        "ten_seat_trip_ids": list(range(19501, 19751)),
        "five_seat_trip_ids": list(range(19751, 20001)),
    }


def build_user_credentials_manifest(sample_count: int = 100) -> dict[str, Any]:
    """Returns deterministic synthetic load-test user emails for Scenarios 3 and 4."""
    if not (1 <= sample_count <= 1000):
        raise ValueError("sample_count must be between 1 and 1000")
    return {
        "note": "Synthetic load-test accounts only (never use in dev/prod).",
        "total_seeded_users": 1000,
        "password_env_hint": "LoadTest@2026",
        "admin_emails": ["loadadmin01@loadtest.local", "loadadmin02@loadtest.local"],
        "sample_user_emails": [
            f"loaduser{i:04d}@loadtest.local" for i in range(1, sample_count + 1)
        ],
    }


def export_all_fixtures(output_dir: Path | str = DEFAULT_OUTPUT_DIR) -> dict[str, Path]:
    """Writes all JSON fixture files and returns a label -> path mapping."""
    out = Path(output_dir)
    out.mkdir(parents=True, exist_ok=True)

    search_filters = build_search_filters()
    catalog_trip_ids = build_catalog_trip_ids(500)
    clean_booking_trip_ids = build_clean_booking_trip_ids()
    contention = build_contention_trip_ids()
    users_manifest = build_user_credentials_manifest(100)

    payloads: dict[str, Any] = {
        "search_filters.json": search_filters,
        "trip_ids.json": catalog_trip_ids,
        "booking_clean_trip_ids.json": clean_booking_trip_ids,
        "contention_trip_ids_10seats.json": contention["ten_seat_trip_ids"],
        "contention_trip_ids_5seats.json": contention["five_seat_trip_ids"],
        "users_sample_100.json": users_manifest,
        "seed_summary.json": {
            "seed_sql": "load-tests/datasets/busbooking_seed_large.sql",
            "counts": {
                "locations": 20,
                "bus_operators": 10,
                "vehicles": 100,
                "routes": 50,
                "users_role_user": 1000,
                "users_role_admin": 2,
                "trips_total": 20000,
                "trips_catalog_general": 18200,
                "trips_catalog_sold_out": 300,
                "trips_clean_booking": 1000,
                "trips_contention_10seats": 250,
                "trips_contention_5seats": 250,
                "bookings_total": 50000,
            },
            "scenario_env_mapping": {
                "scenario_1_baseline_replay_read": {
                    "BUSBOOKING_BASELINE_MODE": "read",
                    "BUSBOOKING_TRIP_ID": "3",
                },
                "scenario_1_baseline_replay_booking": {
                    "BUSBOOKING_BASELINE_MODE": "booking",
                    "BUSBOOKING_BOOKING_TRIP_IDS_FILE": "load-tests/datasets/fixtures/booking_clean_trip_ids.json",
                    "BUSBOOKING_SLOTS_PER_TRIP": "4",
                },
                "scenario_2_read_saturation": {
                    "BUSBOOKING_SEARCH_FILTERS_FILE": "load-tests/datasets/fixtures/search_filters.json",
                    "BUSBOOKING_TRIP_IDS_FILE": "load-tests/datasets/fixtures/trip_ids.json",
                },
                "scenario_3_last_seat_contention": {
                    "contention_10seats_file": "load-tests/datasets/fixtures/contention_trip_ids_10seats.json",
                    "contention_5seats_file": "load-tests/datasets/fixtures/contention_trip_ids_5seats.json",
                    "users_file": "load-tests/datasets/fixtures/users_sample_100.json",
                },
                "scenario_4_mixed_workload": {
                    "search_filters_file": "load-tests/datasets/fixtures/search_filters.json",
                    "clean_booking_trip_ids_file": "load-tests/datasets/fixtures/booking_clean_trip_ids.json",
                    "users_file": "load-tests/datasets/fixtures/users_sample_100.json",
                },
            },
        },
    }

    written: dict[str, Path] = {}
    for filename, data in payloads.items():
        target = out / filename
        target.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        written[filename] = target
    return written


def main() -> None:
    parser = argparse.ArgumentParser(description="Export Phase 2 Locust JSON fixtures.")
    parser.add_argument(
        "--output-dir",
        default=str(DEFAULT_OUTPUT_DIR),
        help="Destination directory for JSON fixture files.",
    )
    args = parser.parse_args()
    written = export_all_fixtures(args.output_dir)
    for name, path in written.items():
        print(f"Wrote {name}: {path}")


if __name__ == "__main__":
    main()
