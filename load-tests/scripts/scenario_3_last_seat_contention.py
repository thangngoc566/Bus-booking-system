"""Scenario 3: Hot-Trip Last-Seat Contention & Multi-User Concurrency Test.

Spawns 50-100 distinct USER accounts concurrently booking a small pool of low-seat hot trips.
Expected business rejections (409 INSUFFICIENT_SEATS, 429 RATE_LIMITED) are classified
separately from 5xx/auth/contract failures and archived via OutcomeCounter.
"""

from __future__ import annotations

import os
import random
import sys
import uuid
from pathlib import Path
from typing import Any

from locust import HttpUser, between, events, task

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from common.locust_helpers import (  # noqa: E402
    OutcomeCounter,
    TokenPool,
    parse_env_float,
    parse_env_int,
    parse_env_int_list,
)

WAIT_MIN = parse_env_float("BUSBOOKING_WAIT_MIN", 0.05)
WAIT_MAX = parse_env_float("BUSBOOKING_WAIT_MAX", 0.15)
HOT_TRIP_IDS = parse_env_int_list("BUSBOOKING_HOT_TRIP_IDS", default=[1])
CONTENTION_QUANTITY = max(1, parse_env_int("BUSBOOKING_CONTENTION_QUANTITY", 1))

TOKEN_POOL = TokenPool.from_env()
OUTCOMES = OutcomeCounter()


@events.test_stop.add_listener
def _flush_outcomes_on_stop(environment: Any, **kwargs: Any) -> None:
    out_file = os.environ.get("BUSBOOKING_OUTCOMES_FILE", "").strip()
    if out_file:
        OUTCOMES.write_json(out_file)


class LastSeatContentionUser(HttpUser):
    """Distinct verified USER account contending for last remaining seats on hot trips."""

    wait_time = between(WAIT_MIN, WAIT_MAX)
    token_pool = TOKEN_POOL
    hot_trip_ids = HOT_TRIP_IDS
    quantity = CONTENTION_QUANTITY
    outcomes = OUTCOMES

    def on_start(self) -> None:
        self.user_index, self.auth_token = self.token_pool.acquire()
        self.passenger_name = f"Contention User {self.user_index}"
        self.passenger_phone = f"090{self.user_index:07d}"

    @task
    def contend_last_seat(self) -> None:
        trip_id = random.choice(self.hot_trip_ids) if self.hot_trip_ids else 1
        idempotency_key = str(uuid.uuid4())
        payload = {
            "tripId": trip_id,
            "passengerName": self.passenger_name,
            "passengerPhone": self.passenger_phone,
            "quantity": self.quantity,
        }
        headers = {
            "Authorization": f"Bearer {self.auth_token}",
            "Idempotency-Key": idempotency_key,
        }
        with self.client.post(
            "/api/bookings",
            json=payload,
            headers=headers,
            name="POST /api/bookings [contention]",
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
                    response.failure(f"Missing positive booking id in 201 response: {body!r}")
                    return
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
