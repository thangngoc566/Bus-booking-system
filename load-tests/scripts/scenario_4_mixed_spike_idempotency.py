"""Scenario 4: Mixed Workload (80% Read / 20% Write+Cancel) + Idempotency & 429 Spike."""

from __future__ import annotations

import os
import random
import sys
import uuid
from collections import deque
from pathlib import Path
from typing import Any

from locust import HttpUser, between, events, task

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from common.locust_helpers import (  # noqa: E402
    OutcomeCounter,
    TokenPool,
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

WAIT_MIN = parse_env_float("BUSBOOKING_WAIT_MIN", 0.1)
WAIT_MAX = parse_env_float("BUSBOOKING_WAIT_MAX", 0.3)
SEARCH_FILTERS: list[dict[str, Any]] = parse_env_json(
    "BUSBOOKING_SEARCH_FILTERS",
    default=DEFAULT_SEARCH_FILTERS,
)
TRIP_IDS = parse_env_int_list("BUSBOOKING_TRIP_IDS", default=DEFAULT_TRIP_IDS)
BOOKING_TRIP_IDS = parse_env_int_list("BUSBOOKING_BOOKING_TRIP_IDS", default=TRIP_IDS)
ENABLE_PAGINATION = parse_env_bool("BUSBOOKING_ENABLE_PAGINATION", False)
PAGE_SIZE = parse_env_int("BUSBOOKING_PAGE_SIZE", 20)
MAX_PAGE = max(1, parse_env_int("BUSBOOKING_MAX_PAGE", 5))
VERIFY_IDEMPOTENCY = parse_env_bool("BUSBOOKING_VERIFY_IDEMPOTENCY", False)
SPIKE_BURST_SIZE = max(0, parse_env_int("BUSBOOKING_SPIKE_BURST_SIZE", 0))

TOKEN_POOL = TokenPool.from_env()
OUTCOMES = OutcomeCounter()


@events.test_stop.add_listener
def _flush_outcomes_on_stop(environment: Any, **kwargs: Any) -> None:
    out_file = os.environ.get("BUSBOOKING_OUTCOMES_FILE", "").strip()
    if out_file:
        OUTCOMES.write_json(out_file)


class MixedWorkloadUser(HttpUser):
    """80% read / 20% booking, cancel, and Idempotency-Key replay workload with optional 429 burst."""

    wait_time = between(WAIT_MIN, WAIT_MAX)
    token_pool = TOKEN_POOL
    search_filters = SEARCH_FILTERS
    trip_ids = TRIP_IDS
    booking_trip_ids = BOOKING_TRIP_IDS
    enable_pagination = ENABLE_PAGINATION
    page_size = PAGE_SIZE
    max_page = MAX_PAGE
    verify_idempotency = VERIFY_IDEMPOTENCY
    spike_burst_size = SPIKE_BURST_SIZE
    outcomes = OUTCOMES

    def on_start(self) -> None:
        self.user_index, self.auth_token = self.token_pool.acquire()
        self.passenger_name = f"Mixed User {self.user_index}"
        self.passenger_phone = f"091{self.user_index:07d}"
        self.owned_booking_ids: deque[int] = deque(maxlen=20)
        if self.spike_burst_size > 0:
            self.trigger_rate_limit_burst(self.spike_burst_size)

    # --- 80% Read Tasks (weights: 45 + 20 + 5 + 10 = 80) ---

    @task(45)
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

    @task(20)
    def get_trip_detail(self) -> None:
        trip_id = random.choice(self.trip_ids) if self.trip_ids else 1
        with self.client.get(
            f"/api/trips/{trip_id}",
            name="GET /api/trips/{id}",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code != 200:
                self.outcomes.inc("unexpected_error")
                response.failure(f"HTTP {response.status_code}")
                return
            try:
                payload = response.json()
            except Exception as exc:
                self.outcomes.inc("unexpected_error")
                response.failure(f"Invalid JSON: {exc}")
                return
            if not isinstance(payload, dict):
                self.outcomes.inc("unexpected_error")
                response.failure(f"Expected object payload, got {type(payload).__name__}")
                return
            response.success()

    @task(5)
    def list_locations(self) -> None:
        self._get_list("/api/locations", name="GET /api/locations", params=None)

    @task(10)
    def list_my_bookings(self) -> None:
        params = build_trip_search_params(
            enable_pagination=self.enable_pagination,
            page=0,
            size=self.page_size,
        )
        self._get_list(
            "/api/users/me/bookings",
            name="GET /api/users/me/bookings",
            params=params or None,
            headers={"Authorization": f"Bearer {self.auth_token}"},
        )

    # --- 20% Write / Cancel / Idempotency Tasks (weights: 12 + 4 + 4 = 20) ---

    @task(12)
    def create_booking(self) -> None:
        trip_id = random.choice(self.booking_trip_ids) if self.booking_trip_ids else 1
        payload = self._booking_payload(trip_id)
        headers = {
            "Authorization": f"Bearer {self.auth_token}",
            "Idempotency-Key": str(uuid.uuid4()),
        }
        with self.client.post(
            "/api/bookings",
            json=payload,
            headers=headers,
            name="POST /api/bookings",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code == 201:
                try:
                    body = response.json()
                    booking_id = int(body.get("id", 0)) if isinstance(body, dict) else 0
                except Exception as exc:
                    self.outcomes.inc("unexpected_error")
                    response.failure(f"Invalid 201 payload: {exc}")
                    return
                if booking_id <= 0:
                    self.outcomes.inc("unexpected_error")
                    response.failure(f"Missing positive booking id: {body!r}")
                    return
                self.owned_booking_ids.append(booking_id)
                self.outcomes.inc("created_201")
                response.success()
            elif response.status_code == 409:
                self.outcomes.inc("conflict_409")
                response.success()
            elif response.status_code == 429:
                self.outcomes.inc("rate_limited_429")
                response.success()
            elif response.status_code == 503:
                self.outcomes.inc("lock_timeout_503")
                response.failure("HTTP 503")
            else:
                self.outcomes.inc("unexpected_error")
                response.failure(f"HTTP {response.status_code}")

    @task(4)
    def cancel_booking(self) -> None:
        if not self.owned_booking_ids:
            self.list_my_bookings()
            return
        booking_id = self.owned_booking_ids.popleft()
        with self.client.delete(
            f"/api/bookings/{booking_id}",
            headers={"Authorization": f"Bearer {self.auth_token}"},
            name="DELETE /api/bookings/{id}",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code == 200:
                self.outcomes.inc("cancelled_200")
                response.success()
            elif response.status_code == 409:
                self.outcomes.inc("cancel_conflict_409")
                response.success()
            elif response.status_code == 429:
                self.outcomes.inc("rate_limited_429")
                response.success()
            elif response.status_code == 503:
                self.outcomes.inc("lock_timeout_503")
                response.failure("HTTP 503")
            else:
                self.outcomes.inc("unexpected_error")
                response.failure(f"HTTP {response.status_code}")

    @task(4)
    def replay_idempotent_booking(self) -> None:
        trip_id = random.choice(self.booking_trip_ids) if self.booking_trip_ids else 1
        payload = self._booking_payload(trip_id)
        idem_key = f"idem-{self.user_index}-{uuid.uuid4()}"
        headers = {
            "Authorization": f"Bearer {self.auth_token}",
            "Idempotency-Key": idem_key,
        }

        first_id: int | None = None
        first_code: str | None = None
        with self.client.post(
            "/api/bookings",
            json=payload,
            headers=headers,
            name="POST /api/bookings [idempotency-first]",
            catch_response=True,
            timeout=15,
        ) as first_resp:
            if first_resp.status_code == 201:
                try:
                    body = first_resp.json()
                    first_id = int(body.get("id", 0)) if isinstance(body, dict) else 0
                    first_code = str(body.get("bookingCode", "")) if isinstance(body, dict) else ""
                except Exception as exc:
                    self.outcomes.inc("unexpected_error")
                    first_resp.failure(f"Invalid 201 payload: {exc}")
                    return
                if first_id <= 0:
                    self.outcomes.inc("unexpected_error")
                    first_resp.failure(f"Missing positive id: {body!r}")
                    return
                self.owned_booking_ids.append(first_id)
                self.outcomes.inc("created_201")
                first_resp.success()
            elif first_resp.status_code == 409:
                self.outcomes.inc("conflict_409")
                first_resp.success()
                return
            elif first_resp.status_code == 429:
                self.outcomes.inc("rate_limited_429")
                first_resp.success()
                return
            elif first_resp.status_code == 503:
                self.outcomes.inc("lock_timeout_503")
                first_resp.failure("HTTP 503")
                return
            else:
                self.outcomes.inc("unexpected_error")
                first_resp.failure(f"HTTP {first_resp.status_code}")
                return

        with self.client.post(
            "/api/bookings",
            json=payload,
            headers=headers,
            name="POST /api/bookings [idempotency-replay]",
            catch_response=True,
            timeout=15,
        ) as replay_resp:
            if replay_resp.status_code == 429:
                self.outcomes.inc("rate_limited_429")
                replay_resp.success()
                return
            if replay_resp.status_code in (200, 201):
                try:
                    replay_body = replay_resp.json()
                    replay_id = int(replay_body.get("id", 0)) if isinstance(replay_body, dict) else 0
                    replay_code = (
                        str(replay_body.get("bookingCode", "")) if isinstance(replay_body, dict) else ""
                    )
                except Exception as exc:
                    self.outcomes.inc("unexpected_error")
                    replay_resp.failure(f"Invalid replay payload: {exc}")
                    return
                if replay_id == first_id and replay_code == first_code:
                    self.outcomes.inc("idempotency_matched")
                    replayed_hdr = None
                    if getattr(replay_resp, "headers", None) is not None:
                        replayed_hdr = (
                            replay_resp.headers.get("Idempotency-Replayed")
                            or replay_resp.headers.get("idempotency-replayed")
                        )
                    if str(replayed_hdr or "").strip().lower() == "true":
                        self.outcomes.inc("idempotency_replayed_header")
                    replay_resp.success()
                else:
                    self.outcomes.inc("idempotency_mismatch")
                    if self.verify_idempotency:
                        replay_resp.failure(
                            f"Duplicate booking created for same Idempotency-Key: {first_id} vs {replay_id}"
                        )
                    else:
                        replay_resp.success()
                return
            if replay_resp.status_code == 503:
                self.outcomes.inc("lock_timeout_503")
                replay_resp.failure("HTTP 503")
                return
            self.outcomes.inc("unexpected_error")
            replay_resp.failure(f"HTTP {replay_resp.status_code}")

    def trigger_rate_limit_burst(self, burst_size: int | None = None) -> int:
        """Fires rapid POST /api/bookings requests to verify HTTP 429 + Retry-After behavior."""
        count = self.spike_burst_size if burst_size is None else int(burst_size)
        trip_id = random.choice(self.booking_trip_ids) if self.booking_trip_ids else 1
        rate_limited = 0

        for _ in range(max(0, count)):
            headers = {
                "Authorization": f"Bearer {self.auth_token}",
                "Idempotency-Key": str(uuid.uuid4()),
            }
            with self.client.post(
                "/api/bookings",
                json=self._booking_payload(trip_id),
                headers=headers,
                name="POST /api/bookings [spike-429]",
                catch_response=True,
                timeout=15,
            ) as response:
                if response.status_code == 429:
                    rate_limited += 1
                    self.outcomes.inc("rate_limited_429")
                    retry_after = None
                    if getattr(response, "headers", None) is not None:
                        retry_after = response.headers.get("Retry-After") or response.headers.get("retry-after")
                    if retry_after:
                        self.outcomes.inc("rate_limited_with_retry_after")
                    response.success()
                elif response.status_code == 201:
                    self.outcomes.inc("created_201")
                    try:
                        body = response.json()
                        if isinstance(body, dict) and int(body.get("id", 0)) > 0:
                            self.owned_booking_ids.append(int(body["id"]))
                    except Exception:
                        pass
                    response.success()
                elif response.status_code == 409:
                    self.outcomes.inc("conflict_409")
                    response.success()
                else:
                    self.outcomes.inc("unexpected_error")
                    response.failure(f"HTTP {response.status_code}")

        return rate_limited

    def _booking_payload(self, trip_id: int) -> dict[str, Any]:
        return {
            "tripId": trip_id,
            "passengerName": self.passenger_name,
            "passengerPhone": self.passenger_phone,
            "quantity": 1,
        }

    def _get_list(
        self,
        path: str,
        *,
        name: str,
        params: dict[str, Any] | None,
        headers: dict[str, str] | None = None,
    ) -> None:
        with self.client.get(
            path,
            params=params,
            headers=headers,
            name=name,
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code == 429:
                self.outcomes.inc("rate_limited_429")
                response.success()
                return
            if response.status_code != 200:
                self.outcomes.inc("unexpected_error")
                response.failure(f"HTTP {response.status_code}")
                return
            try:
                extract_items_from_response(response.json())
            except Exception as exc:
                self.outcomes.inc("unexpected_error")
                response.failure(f"Invalid list/page payload: {exc}")
                return
            response.success()
