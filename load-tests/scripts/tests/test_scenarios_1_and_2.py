"""Unit tests for Scenario 1 (Baseline Replay), Scenario 2 (Read Saturation), and helpers."""

from __future__ import annotations

import json
import os
import sys
import tempfile
import unittest
from collections import deque
from pathlib import Path
from typing import Any

from locust.env import Environment
from locust.exception import StopUser

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import scenario_1_baseline_replay as s1  # noqa: E402
import scenario_2_read_saturation as s2  # noqa: E402
from common import (  # noqa: E402
    build_trip_search_params,
    extract_items_from_response,
    parse_env_int_list,
    parse_env_json,
)


class _FakeResponse:
    def __init__(self, status_code: int, payload: Any) -> None:
        self.status_code = status_code
        self._payload = payload
        self.marked_success = False
        self.failure_message: str | None = None

    def json(self) -> Any:
        return self._payload

    def success(self) -> None:
        self.marked_success = True

    def failure(self, message: str) -> None:
        self.failure_message = message

    def __enter__(self) -> _FakeResponse:
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        return None


class _FakeClient:
    def __init__(self, responder: Any) -> None:
        self.responder = responder
        self.calls: list[dict[str, Any]] = []
        self.responses: list[_FakeResponse] = []

    def get(self, url: str, **kwargs: Any) -> _FakeResponse:
        return self._record("GET", url, **kwargs)

    def post(self, url: str, **kwargs: Any) -> _FakeResponse:
        return self._record("POST", url, **kwargs)

    def _record(self, method: str, url: str, **kwargs: Any) -> _FakeResponse:
        self.calls.append({"method": method, "url": url, **kwargs})
        status_code, payload = self.responder(method, url, kwargs)
        resp = _FakeResponse(status_code, payload)
        self.responses.append(resp)
        return resp


class Scenarios1And2Test(unittest.TestCase):
    @staticmethod
    def _instantiate_user(user_cls: type[Any]) -> Any:
        test_cls = type(
            f"Testable{user_cls.__name__}",
            (user_cls,),
            {"host": "http://127.0.0.1:8085", "abstract": False},
        )
        env = Environment(user_classes=[test_cls], host="http://127.0.0.1:8085")
        return test_cls(env)

    def test_extract_items_supports_phase1_list_and_phase2_paginated_dicts(self) -> None:
        self.assertEqual(extract_items_from_response([{"id": 1}, {"id": 2}]), [{"id": 1}, {"id": 2}])
        self.assertEqual(extract_items_from_response({"items": [{"id": 10}], "page": 0}), [{"id": 10}])
        self.assertEqual(extract_items_from_response({"content": [{"id": 11}]}), [{"id": 11}])
        self.assertEqual(extract_items_from_response({"data": []}), [])

        with self.assertRaises(ValueError):
            extract_items_from_response({"status": "UP"})

    def test_parse_env_json_supports_inline_and_file_override(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            json_file = Path(tmp_dir) / "filters.json"
            json_file.write_text(
                json.dumps([{"originId": 7, "destinationId": 8, "departureDate": "2026-12-20"}]),
                encoding="utf-8",
            )
            ids_file = Path(tmp_dir) / "ids.json"
            ids_file.write_text("[101, 102, 103]", encoding="utf-8")

            old_filters_file = os.environ.get("TEST_FILTERS_FILE")
            old_ids_file = os.environ.get("TEST_IDS_FILE")
            old_inline = os.environ.get("TEST_INLINE_IDS")
            try:
                os.environ["TEST_FILTERS_FILE"] = str(json_file)
                os.environ["TEST_IDS_FILE"] = str(ids_file)
                os.environ["TEST_INLINE_IDS"] = "5, 6, 7"

                loaded_filters = parse_env_json("TEST_FILTERS")
                self.assertEqual(loaded_filters[0]["originId"], 7)
                self.assertEqual(parse_env_int_list("TEST_IDS"), [101, 102, 103])
                self.assertEqual(parse_env_int_list("TEST_INLINE_IDS"), [5, 6, 7])
            finally:
                self._restore_env("TEST_FILTERS_FILE", old_filters_file)
                self._restore_env("TEST_IDS_FILE", old_ids_file)
                self._restore_env("TEST_INLINE_IDS", old_inline)

    def test_build_trip_search_params_handles_filters_and_pagination_toggle(self) -> None:
        unpaginated = build_trip_search_params(
            {"originId": 1, "destinationId": 2, "departureDate": None},
            enable_pagination=False,
        )
        self.assertEqual(unpaginated, {"originId": 1, "destinationId": 2})

        paginated = build_trip_search_params(
            {"originId": 1, "destinationId": 2, "departureDate": "2026-12-20"},
            enable_pagination=True,
            page=3,
            size=25,
        )
        self.assertEqual(
            paginated,
            {
                "originId": 1,
                "destinationId": 2,
                "departureDate": "2026-12-20",
                "page": 3,
                "size": 25,
            },
        )

    def test_baseline_read_user_validates_list_and_paginated_responses_and_flags_errors(self) -> None:
        user = self._instantiate_user(s1.BaselineReadUser)
        user.trip_id = "3"
        user.enable_pagination = False

        client = _FakeClient(
            lambda m, u, kw: (200, [{"id": 3}]) if u == "/api/trips" else (200, {"id": 3, "status": "CANCELLED"})
        )
        user.client = client
        user.list_trips()
        user.trip_detail()

        self.assertEqual(client.calls[0]["url"], "/api/trips")
        self.assertIsNone(client.calls[0]["params"])
        self.assertEqual(client.calls[1]["url"], "/api/trips/3")
        self.assertTrue(all(r.marked_success for r in client.responses))

        # Phase 2 paginated response + error detection
        user.enable_pagination = True
        user.page_size = 15
        paginated_client = _FakeClient(
            lambda m, u, kw: (200, {"items": [{"id": 5}], "totalElements": 1})
            if u == "/api/trips"
            else (500, {"error": "INTERNAL_ERROR"})
        )
        user.client = paginated_client
        user.list_trips()
        user.trip_detail()

        self.assertEqual(paginated_client.calls[0]["params"], {"page": 0, "size": 15})
        self.assertTrue(paginated_client.responses[0].marked_success)
        self.assertEqual(paginated_client.responses[1].failure_message, "HTTP 500")

    def test_baseline_booking_user_drains_queue_and_stops_cleanly(self) -> None:
        user = self._instantiate_user(s1.BaselineBookingUser)
        user.auth_token = "jwt-test-token"
        user.slot_queue = s1.build_booking_slot_queue([10, 20], slots_per_trip=2, seed=42)

        client = _FakeClient(lambda m, u, kw: (201, {"id": 999, "status": "CONFIRMED"}))
        user.client = client

        for _ in range(4):
            user.create_booking()

        self.assertEqual(len(client.calls), 4)
        self.assertTrue(all(c["headers"]["Authorization"] == "Bearer jwt-test-token" for c in client.calls))
        self.assertEqual(sorted(c["json"]["tripId"] for c in client.calls), [10, 10, 20, 20])
        self.assertTrue(all(r.marked_success for r in client.responses))

        with self.assertRaises(StopUser):
            user.create_booking()

    def test_read_saturation_user_executes_all_four_read_endpoints_with_filters_and_pagination(self) -> None:
        user = self._instantiate_user(s2.ReadSaturationUser)
        user.search_filters = [{"originId": 1, "destinationId": 2, "departureDate": "2026-12-25"}]
        user.trip_ids = [77]
        user.enable_pagination = True
        user.page_size = 20
        user.max_page = 3

        def responder(method: str, url: str, kwargs: dict[str, Any]) -> tuple[int, Any]:
            if url == "/api/trips/77":
                return 200, {"id": 77, "status": "SCHEDULED"}
            if url == "/api/locations":
                return 200, [{"id": 1, "name": "My Dinh"}]
            return 200, {"content": [{"id": 77}], "page": 0}

        client = _FakeClient(responder)
        user.client = client
        user.search_trips_filtered()
        user.get_trip_detail()
        user.list_locations()
        user.search_trips_unfiltered()

        self.assertEqual([c["name"] for c in client.calls], [
            "GET /api/trips?filtered",
            "GET /api/trips/{id}",
            "GET /api/locations",
            "GET /api/trips",
        ])
        filtered_params = client.calls[0]["params"]
        self.assertEqual(filtered_params["originId"], 1)
        self.assertEqual(filtered_params["destinationId"], 2)
        self.assertEqual(filtered_params["departureDate"], "2026-12-25")
        self.assertEqual(filtered_params["size"], 20)
        self.assertIn(filtered_params["page"], (0, 1, 2))
        self.assertEqual(client.calls[3]["params"], {"page": 0, "size": 20})
        self.assertTrue(all(r.marked_success for r in client.responses))

    @staticmethod
    def _restore_env(name: str, previous: str | None) -> None:
        if previous is None:
            os.environ.pop(name, None)
        else:
            os.environ[name] = previous


if __name__ == "__main__":
    unittest.main()
