import json
import os
import random
import threading
import uuid

from locust import HttpUser, between, events, task
from locust.exception import StopUser

SCENARIO = os.environ.get("SCENARIO", "stepped_read").strip().lower()

TRIP_POOL = json.loads(os.environ.get("BUSBOOKING_READ_TRIP_IDS", "[1,2,3,4,5,6,7,8,9,10]"))
WRITE_TRIP_POOL = json.loads(os.environ.get("BUSBOOKING_WRITE_TRIP_IDS", "[10002]"))
HOT_TRIP_ID = int(os.environ.get("BUSBOOKING_HOT_TRIP_ID", "10001"))
ROUTE_PAIRS = json.loads(os.environ.get("BUSBOOKING_ROUTE_PAIRS", "[[1,51],[2,52],[3,53]]"))
TOKENS = json.loads(os.environ.get("BUSBOOKING_TEST_JWTS", "[]"))
USE_PAGINATION = os.environ.get("BUSBOOKING_USE_PAGINATION", "true").lower() == "true"

_counter_lock = threading.Lock()
_seq = 0
_hot_counts = {"won_201": 0, "sold_out_409": 0, "other_error": 0, "statuses": {}}


@events.quitting.add_listener
def _write_hot_summary(environment, **kwargs):
    out_path = os.environ.get("BUSBOOKING_HOT_SUMMARY_PATH")
    if SCENARIO == "hot_trip_contention" and out_path:
        with open(out_path, "w", encoding="utf-8") as handle:
            json.dump(_hot_counts, handle, indent=2)


def next_seq() -> int:
    global _seq
    with _counter_lock:
        _seq += 1
        return _seq


class SteppedReadUser(HttpUser):
    wait_time = between(0.05, 0.2)

    def on_start(self):
        if SCENARIO != "stepped_read":
            raise StopUser()

    @task(5)
    def search_trips(self):
        origin_id, dest_id = random.choice(ROUTE_PAIRS)
        suffix = "&page=0&size=20" if USE_PAGINATION else ""
        self.client.get(
            f"/api/trips?originId={origin_id}&destinationId={dest_id}{suffix}",
            name="GET /api/trips?route",
            timeout=15,
        )

    @task(3)
    def trip_detail(self):
        tid = random.choice(TRIP_POOL)
        self.client.get(f"/api/trips/{tid}", name="GET /api/trips/{id}", timeout=15)

    @task(2)
    def list_locations(self):
        suffix = "?page=0&size=20" if USE_PAGINATION else ""
        self.client.get(f"/api/locations{suffix}", name="GET /api/locations", timeout=15)


class MixedWorkloadUser(HttpUser):
    wait_time = between(0.05, 0.2)

    def on_start(self):
        if SCENARIO != "mixed_80_20":
            raise StopUser()
        if not TOKENS:
            raise RuntimeError("BUSBOOKING_TEST_JWTS is required for mixed_80_20")
        self.token = random.choice(TOKENS)

    @task(40)
    def search_trips(self):
        origin_id, dest_id = random.choice(ROUTE_PAIRS)
        suffix = "&page=0&size=20" if USE_PAGINATION else ""
        self.client.get(
            f"/api/trips?originId={origin_id}&destinationId={dest_id}{suffix}",
            name="GET /api/trips?route",
            timeout=15,
        )

    @task(25)
    def trip_detail(self):
        tid = random.choice(TRIP_POOL)
        self.client.get(f"/api/trips/{tid}", name="GET /api/trips/{id}", timeout=15)

    @task(15)
    def list_locations(self):
        suffix = "?page=0&size=20" if USE_PAGINATION else ""
        self.client.get(f"/api/locations{suffix}", name="GET /api/locations", timeout=15)

    @task(12)
    def create_booking(self):
        trip_id = random.choice(WRITE_TRIP_POOL)
        idem_key = str(uuid.uuid4())
        with self.client.post(
            "/api/bookings",
            json={
                "tripId": trip_id,
                "passengerName": "Mixed Load User",
                "passengerPhone": "0901234567",
                "quantity": 1,
            },
            headers={
                "Authorization": f"Bearer {self.token}",
                "Idempotency-Key": idem_key,
            },
            name="POST /api/bookings (mixed)",
            catch_response=True,
            timeout=15,
        ) as resp:
            if resp.status_code == 201:
                resp.success()
            elif resp.status_code == 409:
                resp.failure("409 conflict (pool exhausted)")
            else:
                resp.failure(f"HTTP {resp.status_code}")

    @task(8)
    def my_bookings(self):
        suffix = "?page=0&size=10" if USE_PAGINATION else ""
        with self.client.get(
            f"/api/users/me/bookings{suffix}",
            headers={"Authorization": f"Bearer {self.token}"},
            name="GET /api/users/me/bookings",
            catch_response=True,
            timeout=15,
        ) as resp:
            if resp.status_code == 200:
                resp.success()
            else:
                resp.failure(f"HTTP {resp.status_code}")


class HotTripContentionUser(HttpUser):
    wait_time = between(0.01, 0.05)

    def on_start(self):
        if SCENARIO != "hot_trip_contention":
            raise StopUser()
        if not TOKENS:
            raise RuntimeError("BUSBOOKING_TEST_JWTS is required for hot_trip_contention")
        self.token = random.choice(TOKENS)

    @task
    def race_hot_trip(self):
        with self.client.post(
            "/api/bookings",
            json={
                "tripId": HOT_TRIP_ID,
                "passengerName": "Hot Seat Contender",
                "passengerPhone": "0908889999",
                "quantity": 1,
            },
            headers={
                "Authorization": f"Bearer {self.token}",
                "Idempotency-Key": str(uuid.uuid4()),
            },
            name="POST /api/bookings (hot trip)",
            catch_response=True,
            timeout=15,
        ) as resp:
            code = str(resp.status_code)
            with _counter_lock:
                _hot_counts["statuses"][code] = _hot_counts["statuses"].get(code, 0) + 1
                if resp.status_code == 201:
                    _hot_counts["won_201"] += 1
                    resp.success()
                elif resp.status_code == 409:
                    _hot_counts["sold_out_409"] += 1
                    resp.success()
                else:
                    _hot_counts["other_error"] += 1
                    resp.failure(f"Unexpected HTTP {resp.status_code}")


class IdempotencyReplayUser(HttpUser):
    wait_time = between(0.1, 0.3)

    def on_start(self):
        if SCENARIO != "idempotency_replay":
            raise StopUser()
        if not TOKENS:
            raise RuntimeError("BUSBOOKING_TEST_JWTS is required for idempotency_replay")
        self.token = TOKENS[next_seq() % len(TOKENS)]

    @task
    def replay_and_conflict(self):
        trip_id = random.choice(WRITE_TRIP_POOL)
        key = f"idem-bench-{uuid.uuid4()}"
        headers = {"Authorization": f"Bearer {self.token}", "Idempotency-Key": key}
        payload_1 = {
            "tripId": trip_id,
            "passengerName": "Idempotency Tester",
            "passengerPhone": "0901234567",
            "quantity": 1,
        }
        first_id = None
        for attempt in range(3):
            with self.client.post(
                "/api/bookings",
                json=payload_1,
                headers=headers,
                name="POST /api/bookings (idempotent replay)",
                catch_response=True,
                timeout=15,
            ) as resp:
                if resp.status_code != 201:
                    resp.failure(f"Expected 201 on attempt {attempt + 1}, got {resp.status_code}")
                    return
                bid = resp.json().get("id")
                if first_id is None:
                    first_id = bid
                    resp.success()
                elif bid == first_id:
                    resp.success()
                else:
                    resp.failure(f"Duplicate booking created! first={first_id}, replay={bid}")

        payload_conflict = dict(payload_1, quantity=2)
        with self.client.post(
            "/api/bookings",
            json=payload_conflict,
            headers=headers,
            name="POST /api/bookings (idempotency 409 conflict)",
            catch_response=True,
            timeout=15,
        ) as resp:
            if resp.status_code == 409:
                resp.success()
            else:
                resp.failure(f"Expected 409 on payload mismatch, got {resp.status_code}")


class SmtpOutageRegisterUser(HttpUser):
    wait_time = between(0.2, 0.5)

    def on_start(self):
        if SCENARIO != "smtp_outage":
            raise StopUser()

    @task
    def register_during_outage(self):
        seq = next_seq()
        with self.client.post(
            "/api/auth/register",
            json={
                "fullName": f"Smtp Outage User {seq}",
                "email": f"outage-{seq}-{uuid.uuid4().hex[:6]}@busbooking.local",
                "password": "OutageUserPass123!",
                "phone": "0901234567",
            },
            name="POST /api/auth/register (SMTP outage)",
            catch_response=True,
            timeout=20,
        ) as resp:
            if resp.status_code == 201:
                resp.success()
            else:
                resp.failure(f"HTTP {resp.status_code}")
