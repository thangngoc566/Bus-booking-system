"""Scenario 1: Phase 1 Parity Baseline Replay (GET Trip & POST Booking).

Reproduces Phase 1 workloads identically for fair M0 vs M1 vs M2 comparison while
accepting both Phase 1 JSON arrays and Phase 2 paginated responses.
"""

from __future__ import annotations

import random
import sys
from collections import deque
from pathlib import Path
from typing import Any

from locust import HttpUser, between, task
from locust.exception import StopUser

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from common.locust_helpers import (  # noqa: E402
    build_trip_search_params,
    extract_items_from_response,
    parse_env_bool,
    parse_env_int,
    parse_env_int_list,
)


def build_booking_slot_queue(
    trip_ids: list[int],
    slots_per_trip: int = 4,
    seed: int | None = None,
) -> deque[int]:
    """Builds a shuffled queue assigning exactly slots_per_trip requests per trip ID."""
    if slots_per_trip < 1:
        raise ValueError("slots_per_trip must be >= 1")
    slots = [int(trip_id) for trip_id in trip_ids for _ in range(slots_per_trip)]
    rng = random.Random(seed) if seed is not None else random
    rng.shuffle(slots)
    return deque(slots)


BASELINE_MODE = str(__import__("os").environ.get("BUSBOOKING_BASELINE_MODE", "read")).strip().lower()
TRIP_ID = str(__import__("os").environ.get("BUSBOOKING_TRIP_ID", "3")).strip()
ENABLE_PAGINATION = parse_env_bool("BUSBOOKING_ENABLE_PAGINATION", False)
PAGE_SIZE = parse_env_int("BUSBOOKING_PAGE_SIZE", 20)
TEST_JWT = str(__import__("os").environ.get("BUSBOOKING_TEST_JWT", "")).strip()
BOOKING_TRIP_IDS = parse_env_int_list("BUSBOOKING_BOOKING_TRIP_IDS", default=[])
SLOTS_PER_TRIP = parse_env_int("BUSBOOKING_SLOTS_PER_TRIP", 4)
BOOKING_SLOT_QUEUE = (
    build_booking_slot_queue(BOOKING_TRIP_IDS, slots_per_trip=SLOTS_PER_TRIP)
    if BOOKING_TRIP_IDS
    else deque()
)


class BaselineReadUser(HttpUser):
    """Replays Phase 1 GET /api/trips (weight 3) and GET /api/trips/{id} (weight 1)."""

    abstract = BASELINE_MODE != "read"
    wait_time = between(0.2, 0.6)
    trip_id = TRIP_ID
    enable_pagination = ENABLE_PAGINATION
    page_size = PAGE_SIZE

    @task(3)
    def list_trips(self) -> None:
        params = build_trip_search_params(
            enable_pagination=self.enable_pagination,
            page=0,
            size=self.page_size,
        )
        with self.client.get(
            "/api/trips",
            params=params or None,
            name="GET /api/trips",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code != 200:
                response.failure(f"HTTP {response.status_code}")
                return
            try:
                extract_items_from_response(response.json())
            except Exception as exc:
                response.failure(f"Invalid trips payload: {exc}")
                return
            response.success()

    @task(1)
    def trip_detail(self) -> None:
        with self.client.get(
            f"/api/trips/{self.trip_id}",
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


class BaselineBookingUser(HttpUser):
    """Replays Phase 1 POST /api/bookings across pre-allocated clean trip slots."""

    abstract = BASELINE_MODE != "booking"
    wait_time = between(0.2, 0.6)
    auth_token = TEST_JWT
    slot_queue: deque[int] = BOOKING_SLOT_QUEUE

    @task
    def create_booking(self) -> None:
        if not self.auth_token:
            raise RuntimeError("BUSBOOKING_TEST_JWT must be configured for BaselineBookingUser")
        try:
            trip_id = self.slot_queue.popleft()
        except IndexError as exc:
            raise StopUser() from exc

        payload: dict[str, Any] = {
            "tripId": trip_id,
            "passengerName": "Kaggle Tester",
            "passengerPhone": "0901234567",
            "quantity": 1,
        }
        with self.client.post(
            "/api/bookings",
            json=payload,
            headers={"Authorization": f"Bearer {self.auth_token}"},
            name="POST /api/bookings",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code == 201:
                response.success()
            else:
                response.failure(f"HTTP {response.status_code}")
