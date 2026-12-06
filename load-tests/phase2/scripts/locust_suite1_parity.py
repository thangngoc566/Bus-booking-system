import json
import os
import random
import threading
from collections import deque

from locust import HttpUser, between, task
from locust.exception import StopUser

MODE = os.environ.get("PARITY_MODE", "read").strip().lower()
TRIP_ID = os.environ.get("BUSBOOKING_TRIP_ID", "1")
READ_PAGE_PARAMS = os.environ.get("BUSBOOKING_READ_QUERY", "")

_lock = threading.Lock()
_queue = None
_tokens = []

if MODE == "booking":
    if "BUSBOOKING_TEST_JWTS" in os.environ:
        _tokens = json.loads(os.environ["BUSBOOKING_TEST_JWTS"])
    elif "BUSBOOKING_TEST_JWT" in os.environ:
        _tokens = [os.environ["BUSBOOKING_TEST_JWT"]]
    else:
        raise RuntimeError("Missing BUSBOOKING_TEST_JWTS or BUSBOOKING_TEST_JWT for booking mode")

    trip_ids = json.loads(os.environ["BUSBOOKING_BOOKING_TRIP_IDS"])
    slots_per_trip = int(os.environ.get("SLOTS_PER_TRIP", "4"))
    slots = [tid for tid in trip_ids for _ in range(slots_per_trip)]
    random.shuffle(slots)
    _queue = deque(slots)


class ParityReadUser(HttpUser):
    wait_time = between(0.2, 0.6)

    def on_start(self):
        if MODE != "read":
            raise StopUser()

    @task(3)
    def list_trips(self):
        path = f"/api/trips{READ_PAGE_PARAMS}"
        self.client.get(path, name="GET /api/trips", timeout=15)

    @task(1)
    def trip_detail(self):
        self.client.get(f"/api/trips/{TRIP_ID}", name="GET /api/trips/{id}", timeout=15)


class ParityBookingUser(HttpUser):
    wait_time = between(0.2, 0.6)

    def on_start(self):
        if MODE != "booking":
            raise StopUser()
        self.token = random.choice(_tokens)

    @task
    def create_booking(self):
        with _lock:
            if not _queue:
                raise StopUser()
            trip_id = _queue.popleft()

        with self.client.post(
            "/api/bookings",
            json={
                "tripId": trip_id,
                "passengerName": "Kaggle Parity Tester",
                "passengerPhone": "0901234567",
                "quantity": 1,
            },
            headers={"Authorization": f"Bearer {self.token}"},
            name="POST /api/bookings",
            catch_response=True,
            timeout=15,
        ) as response:
            if response.status_code == 201:
                response.success()
            else:
                response.failure(f"HTTP {response.status_code}")
