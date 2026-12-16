"""Unit tests for Scenario 3 (Last-Seat Contention) and Scenario 4 (Mixed 80/20 + Idempotency + 429)."""

from __future__ import annotations

import json
import os
import sys
import tempfile
import unittest
from collections import Counter
from pathlib import Path
from typing import Any

from locust.env import Environment

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import scenario_3_last_seat_contention as s3  # noqa: E402
import scenario_4_mixed_spike_idempotency as s4  # noqa: E402
from common import OutcomeCounter, TokenPool  # noqa: E402


class _FakeResponse:
    def __init__(self, status_code: int, payload: Any, headers: dict[str, str] | None = None) -> None:
        self.status_code = status_code
        self._payload = payload
        self.headers = headers or {}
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

    def delete(self, url: str, **kwargs: Any) -> _FakeResponse:
        return self._record("DELETE", url, **kwargs)

    def _record(self, method: str, url: str, **kwargs: Any) -> _FakeResponse:
        self.calls.append({"method": method, "url": url, **kwargs})
        result = self.responder(method, url, kwargs)
        if len(result) == 3:
            status_code, payload, headers = result
        else:
            status_code, payload = result
            headers = {}
        resp = _FakeResponse(status_code, payload, headers=headers)
        self.responses.append(resp)
        return resp


class Scenarios3And4Test(unittest.TestCase):
    @staticmethod
    def _instantiate_user(user_cls: type[Any]) -> Any:
        test_cls = type(
            f"Testable{user_cls.__name__}",
            (user_cls,),
            {"host": "http://127.0.0.1:8085", "abstract": False},
        )
        env = Environment(user_classes=[test_cls], host="http://127.0.0.1:8085")
        return test_cls(env)

    def test_token_pool_assigns_distinct_tokens_round_robin_and_loads_from_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp_path = Path(tmp_dir)
            tokens_file = tmp_path / "tokens.json"
            tokens = [f"jwt-user-{i}" for i in range(1, 51)]
            tokens_file.write_text(json.dumps(tokens), encoding="utf-8")

            prev_file = os.environ.get("BUSBOOKING_USER_TOKENS_FILE")
            try:
                os.environ["BUSBOOKING_USER_TOKENS_FILE"] = str(tokens_file)
                pool = TokenPool.from_env()
            finally:
                if prev_file is None:
                    os.environ.pop("BUSBOOKING_USER_TOKENS_FILE", None)
                else:
                    os.environ["BUSBOOKING_USER_TOKENS_FILE"] = prev_file

            self.assertEqual(len(pool), 50)
            acquired = [pool.acquire() for _ in range(50)]
            self.assertEqual([idx for idx, _ in acquired], list(range(1, 51)))
            self.assertEqual([tok for _, tok in acquired], tokens)
            self.assertEqual(pool.acquire(), (1, "jwt-user-1"))

            counter = OutcomeCounter()
            counter.inc("created_201", 3)
            counter.inc("conflict_409", 2)
            out_json = counter.write_json(tmp_path / "outcomes.json")
            self.assertEqual(
                json.loads(out_json.read_text(encoding="utf-8")),
                {"conflict_409": 2, "created_201": 3},
            )

    def test_scenario_3_classifies_201_409_429_as_expected_and_500_as_failure(self) -> None:
        pool = TokenPool(["tok-1", "tok-2"])
        outcomes = OutcomeCounter()
        statuses = iter([
            (201, {"id": 101, "status": "CONFIRMED"}),
            (409, {"error": "INSUFFICIENT_SEATS"}),
            (429, {"error": "RATE_LIMITED"}),
            (503, {"error": "LOCK_TIMEOUT"}),
            (500, {"error": "INTERNAL_ERROR"}),
        ])
        client = _FakeClient(lambda m, u, kw: next(statuses))

        user1 = self._instantiate_user(s3.LastSeatContentionUser)
        user1.token_pool = pool
        user1.hot_trip_ids = [9]
        user1.outcomes = outcomes
        user1.client = client
        user1.on_start()

        user2 = self._instantiate_user(s3.LastSeatContentionUser)
        user2.token_pool = pool
        user2.hot_trip_ids = [9]
        user2.outcomes = outcomes
        user2.client = client
        user2.on_start()

        self.assertEqual(user1.auth_token, "tok-1")
        self.assertEqual(user2.auth_token, "tok-2")
        self.assertRegex(user1.passenger_phone, r"^090\d{7}$")
        self.assertNotEqual(user1.passenger_phone, user2.passenger_phone)

        user1.contend_last_seat()
        user2.contend_last_seat()
        user1.contend_last_seat()
        user2.contend_last_seat()
        user1.contend_last_seat()

        self.assertEqual(
            outcomes.snapshot(),
            {
                "conflict_409": 1,
                "created_201": 1,
                "lock_timeout_503": 1,
                "rate_limited_429": 1,
                "unexpected_error": 1,
            },
        )
        self.assertTrue(client.responses[0].marked_success)
        self.assertTrue(client.responses[1].marked_success)
        self.assertTrue(client.responses[2].marked_success)
        self.assertEqual(client.responses[3].failure_message, "HTTP 503")
        self.assertEqual(client.responses[4].failure_message, "HTTP 500")
        for call in client.calls:
            self.assertIn("Idempotency-Key", call["headers"])
            self.assertEqual(call["json"]["tripId"], 9)

    def test_scenario_4_task_weights_enforce_exact_80_20_read_write_mix(self) -> None:
        counts = Counter(fn.__name__ for fn in s4.MixedWorkloadUser.tasks)
        read_weight = (
            counts["search_trips_filtered"]
            + counts["get_trip_detail"]
            + counts["list_locations"]
            + counts["list_my_bookings"]
        )
        write_weight = (
            counts["create_booking"]
            + counts["cancel_booking"]
            + counts["replay_idempotent_booking"]
        )
        self.assertEqual(read_weight, 80)
        self.assertEqual(write_weight, 20)
        self.assertEqual(read_weight + write_weight, 100)

    def test_scenario_4_read_and_booking_cancel_lifecycle(self) -> None:
        user = self._instantiate_user(s4.MixedWorkloadUser)
        user.token_pool = TokenPool(["mix-tok-1"])
        user.search_filters = [{"originId": 1, "destinationId": 2}]
        user.trip_ids = [11]
        user.booking_trip_ids = [11]
        user.enable_pagination = True
        user.page_size = 20
        user.max_page = 2
        user.spike_burst_size = 0
        user.outcomes = OutcomeCounter()

        def responder(method: str, url: str, kwargs: dict[str, Any]) -> tuple[int, Any]:
            if method == "GET" and url == "/api/trips":
                return 200, {"items": [{"id": 11}]}
            if method == "GET" and url == "/api/trips/11":
                return 200, {"id": 11, "status": "SCHEDULED"}
            if method == "GET" and url == "/api/locations":
                return 200, [{"id": 1, "name": "My Dinh"}]
            if method == "GET" and url == "/api/users/me/bookings":
                return 200, {"content": [{"id": 501}]}
            if method == "POST" and url == "/api/bookings":
                return 201, {"id": 501, "bookingCode": "BK-501"}
            if method == "DELETE" and url == "/api/bookings/501":
                return 200, {"id": 501, "status": "CANCELLED"}
            return 500, {}

        client = _FakeClient(responder)
        user.client = client
        user.on_start()

        user.search_trips_filtered()
        user.get_trip_detail()
        user.list_locations()
        user.list_my_bookings()
        user.create_booking()
        user.cancel_booking()

        self.assertEqual([c["method"] for c in client.calls], ["GET", "GET", "GET", "GET", "POST", "DELETE"])
        self.assertEqual(client.calls[5]["url"], "/api/bookings/501")
        self.assertEqual(user.outcomes.snapshot(), {"cancelled_200": 1, "created_201": 1})
        self.assertTrue(all(r.marked_success for r in client.responses))

    def test_scenario_4_idempotency_replay_passes_when_same_booking_returned(self) -> None:
        user = self._instantiate_user(s4.MixedWorkloadUser)
        user.token_pool = TokenPool(["idem-tok"])
        user.booking_trip_ids = [15]
        user.verify_idempotency = True
        user.spike_burst_size = 0
        user.outcomes = OutcomeCounter()

        replay_pair = iter([
            (201, {"id": 777, "bookingCode": "BK-777"}, {}),
            (201, {"id": 777, "bookingCode": "BK-777"}, {"Idempotency-Replayed": "true"}),
        ])
        client = _FakeClient(lambda m, u, kw: next(replay_pair))
        user.client = client
        user.on_start()

        user.replay_idempotent_booking()

        self.assertEqual(len(client.calls), 2)
        key_first = client.calls[0]["headers"]["Idempotency-Key"]
        key_replay = client.calls[1]["headers"]["Idempotency-Key"]
        self.assertEqual(key_first, key_replay)
        self.assertEqual(client.calls[0]["json"], client.calls[1]["json"])
        self.assertTrue(all(r.marked_success for r in client.responses))
        self.assertEqual(
            user.outcomes.snapshot(),
            {"created_201": 1, "idempotency_matched": 1, "idempotency_replayed_header": 1},
        )

    def test_scenario_4_idempotency_replay_flags_mismatch_when_verified(self) -> None:
        responses = iter([
            (201, {"id": 801, "bookingCode": "BK-801"}),
            (201, {"id": 802, "bookingCode": "BK-802"}),
            (201, {"id": 803, "bookingCode": "BK-803"}),
            (201, {"id": 804, "bookingCode": "BK-804"}),
        ])
        client = _FakeClient(lambda m, u, kw: next(responses))

        user = self._instantiate_user(s4.MixedWorkloadUser)
        user.token_pool = TokenPool(["idem-tok"])
        user.booking_trip_ids = [15]
        user.verify_idempotency = True
        user.spike_burst_size = 0
        user.outcomes = OutcomeCounter()
        user.client = client
        user.on_start()

        # With verify_idempotency=True -> replay fails Locust assertion
        user.replay_idempotent_booking()
        self.assertIn("Duplicate booking created", client.responses[1].failure_message or "")

        # With verify_idempotency=False (M0 baseline mode) -> records mismatch without failing
        user.verify_idempotency = False
        user.replay_idempotent_booking()
        self.assertTrue(client.responses[3].marked_success)
        self.assertEqual(user.outcomes.snapshot()["idempotency_mismatch"], 2)

    def test_scenario_4_rate_limit_burst_tracks_429_and_retry_after_header(self) -> None:
        burst_responses = iter([
            (201, {"id": 901, "bookingCode": "BK-901"}, {}),
            (429, {"error": "RATE_LIMITED"}, {"Retry-After": "60"}),
            (429, {"error": "RATE_LIMITED"}, {"Retry-After": "59"}),
            (409, {"error": "INSUFFICIENT_SEATS"}, {}),
            (500, {"error": "INTERNAL_ERROR"}, {}),
        ])
        client = _FakeClient(lambda m, u, kw: next(burst_responses))

        user = self._instantiate_user(s4.MixedWorkloadUser)
        user.token_pool = TokenPool(["spike-tok"])
        user.booking_trip_ids = [25]
        user.spike_burst_size = 0
        user.outcomes = OutcomeCounter()
        user.client = client
        user.on_start()

        hit_429 = user.trigger_rate_limit_burst(5)

        self.assertEqual(hit_429, 2)
        self.assertEqual(
            user.outcomes.snapshot(),
            {
                "conflict_409": 1,
                "created_201": 1,
                "rate_limited_429": 2,
                "rate_limited_with_retry_after": 2,
                "unexpected_error": 1,
            },
        )
        self.assertTrue(client.responses[1].marked_success)
        self.assertTrue(client.responses[2].marked_success)
        self.assertEqual(client.responses[4].failure_message, "HTTP 500")


if __name__ == "__main__":
    unittest.main()
