"""Scenario 2: Read Saturation benchmark for measuring Max RPS across 10k-30k trips."""

from __future__ import annotations

import random
import sys
from pathlib import Path
from typing import Any

from locust import HttpUser, between, task

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from common.locust_helpers import (  # noqa: E402
    build_trip_search_params,
    extract_items_from_response,
    parse_env_bool,
    parse_env_float,
    parse_env_int,
    parse_env_int_list,
    parse_env_json,
)

DEFAULT_SEARCH_FILTERS: list[dict[str, Any]] = [
    {"originId": 1, "destinationId": 2},
    {"originId": 3, "destinationId": 4},
]
DEFAULT_TRIP_IDS: list[int] = [1, 2, 3, 4, 5]

WAIT_MIN = parse_env_float("BUSBOOKING_WAIT_MIN", 0.02)
WAIT_MAX = parse_env_float("BUSBOOKING_WAIT_MAX", 0.08)
SEARCH_FILTERS: list[dict[str, Any]] = parse_env_json(
    "BUSBOOKING_SEARCH_FILTERS",
    default=DEFAULT_SEARCH_FILTERS,
)
TRIP_IDS: list[int] = parse_env_int_list("BUSBOOKING_TRIP_IDS", default=DEFAULT_TRIP_IDS)
ENABLE_PAGINATION = parse_env_bool("BUSBOOKING_ENABLE_PAGINATION", False)
PAGE_SIZE = parse_env_int("BUSBOOKING_PAGE_SIZE", 20)
MAX_PAGE = max(1, parse_env_int("BUSBOOKING_MAX_PAGE", 5))


class ReadSaturationUser(HttpUser):
    """High-rate read workload exercising filtered search, detail, locations, and catalog reads."""

    wait_time = between(WAIT_MIN, WAIT_MAX)
    search_filters = SEARCH_FILTERS
    trip_ids = TRIP_IDS
    enable_pagination = ENABLE_PAGINATION
    page_size = PAGE_SIZE
    max_page = MAX_PAGE

    @task(5)
    def search_trips_filtered(self) -> None:
        route_filter = random.choice(self.search_filters) if self.search_filters else {}
        page = random.randint(0, max(0, self.max_page - 1))
        params = build_trip_search_params(
            route_filter,
            enable_pagination=self.enable_pagination,
            page=page,
            size=self.page_size,
        )
        self._get_list("/api/trips", name="GET /api/trips?filtered", params=params or None)

    @task(3)
    def get_trip_detail(self) -> None:
        trip_id = random.choice(self.trip_ids) if self.trip_ids else 1
        with self.client.get(
            f"/api/trips/{trip_id}",
            name="GET /api/trips/{id}",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code != 200:
                response.failure(f"HTTP {response.status_code}")
                return
            try:
                payload = response.json()
            except Exception as exc:
                response.failure(f"Invalid JSON: {exc}")
                return
            if not isinstance(payload, dict):
                response.failure(f"Expected object payload, got {type(payload).__name__}")
                return
            response.success()

    @task(1)
    def list_locations(self) -> None:
        self._get_list("/api/locations", name="GET /api/locations", params=None)

    @task(1)
    def search_trips_unfiltered(self) -> None:
        params = build_trip_search_params(
            enable_pagination=self.enable_pagination,
            page=0,
            size=self.page_size,
        )
        self._get_list("/api/trips", name="GET /api/trips", params=params or None)

    def _get_list(self, path: str, *, name: str, params: dict[str, Any] | None) -> None:
        with self.client.get(
            path,
            params=params,
            name=name,
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code != 200:
                response.failure(f"HTTP {response.status_code}")
                return
            try:
                extract_items_from_response(response.json())
            except Exception as exc:
                response.failure(f"Invalid list/page payload: {exc}")
                return
            response.success()
