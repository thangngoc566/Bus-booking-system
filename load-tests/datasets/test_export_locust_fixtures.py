"""Unit tests verifying large seed Locust fixtures interoperate with Member C's helpers."""

from __future__ import annotations

import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

DATASETS_DIR = Path(__file__).resolve().parent
SCRIPTS_DIR = DATASETS_DIR.parent / "scripts"
for path in (DATASETS_DIR, SCRIPTS_DIR):
    if str(path) not in sys.path:
        sys.path.insert(0, str(path))

import export_locust_fixtures as exporter  # noqa: E402
from common.locust_helpers import (  # noqa: E402
    build_trip_search_params,
    extract_items_from_response,
    parse_env_int_list,
    parse_env_json,
)


class ExportLocustFixturesTest(unittest.TestCase):
    def test_routes_are_50_unique_directed_pairs_with_no_self_loops(self) -> None:
        routes = exporter.build_routes()
        self.assertEqual(len(routes), 50)
        pairs = {(r["originId"], r["destinationId"]) for r in routes}
        self.assertEqual(len(pairs), 50)
        for origin, dest in pairs:
            self.assertNotEqual(origin, dest)
            self.assertTrue(1 <= origin <= 20)
            self.assertTrue(1 <= dest <= 20)
        # Match Scenario 2 defaults.
        self.assertEqual((routes[0]["originId"], routes[0]["destinationId"]), (1, 2))
        self.assertEqual((routes[1]["originId"], routes[1]["destinationId"]), (3, 4))

    def test_exported_fixtures_load_via_member_c_locust_helpers(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            written = exporter.export_all_fixtures(tmp)
            env = {
                "BUSBOOKING_SEARCH_FILTERS_FILE": str(written["search_filters.json"]),
                "BUSBOOKING_TRIP_IDS_FILE": str(written["trip_ids.json"]),
                "BUSBOOKING_BOOKING_TRIP_IDS_FILE": str(written["booking_clean_trip_ids.json"]),
            }
            with mock.patch.dict(os.environ, env, clear=False):
                filters = parse_env_json("BUSBOOKING_SEARCH_FILTERS")
                trip_ids = parse_env_int_list("BUSBOOKING_TRIP_IDS")
                booking_ids = parse_env_int_list("BUSBOOKING_BOOKING_TRIP_IDS")

            self.assertEqual(len(filters), 100)
            self.assertEqual(len(trip_ids), 500)
            self.assertNotIn(3, trip_ids)  # ID 3 is CANCELLED
            self.assertEqual(len(booking_ids), 1000)
            self.assertEqual(booking_ids[0], 18501)
            self.assertEqual(booking_ids[-1], 19500)

            params = build_trip_search_params(filters[50], enable_pagination=True, page=0, size=20)
            self.assertIn("originId", params)
            self.assertIn("destinationId", params)
            self.assertIn("departureDate", params)
            self.assertEqual(params["page"], 0)
            self.assertEqual(params["size"], 20)

    def test_phase2_page_response_envelope_is_accepted_by_locust_helpers(self) -> None:
        page_payload = {
            "items": [{"id": 1}, {"id": 2}],
            "page": 0,
            "size": 20,
            "totalElements": 2,
            "totalPages": 1,
            "hasNext": False,
            "hasPrevious": False,
        }
        items = extract_items_from_response(page_payload)
        self.assertEqual(len(items), 2)
        self.assertEqual(items[0]["id"], 1)


if __name__ == "__main__":
    unittest.main()
