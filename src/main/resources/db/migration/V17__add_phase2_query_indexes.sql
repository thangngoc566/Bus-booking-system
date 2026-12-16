-- Phase 2 (Member A): Restore the 4 deferred catalog indexes from V16 and add
-- composite query-acceleration indexes proven by EXPLAIN (ANALYZE, BUFFERS) on
-- the 20,000-trip / 50,000-booking benchmark dataset.
SET LOCAL lock_timeout = '5s';

-- 1. Restore the 4 catalog indexes deferred in V16 (keeping V16 untouched)
CREATE INDEX idx_routes_destination_id ON public.routes (destination_id);
CREATE INDEX idx_trips_route_id ON public.trips (route_id);
CREATE INDEX idx_vehicles_operator_id ON public.vehicles (operator_id);
CREATE INDEX idx_trips_vehicle_id ON public.trips (vehicle_id);

-- 2. Composite indexes for paginated public/admin trip searches & ordering
CREATE INDEX idx_trips_route_departure_id
    ON public.trips (route_id, departure_time, id);

CREATE INDEX idx_trips_status_departure_id
    ON public.trips (status, departure_time, id);

-- 3. Composite indexes for user booking history, admin booking filters & seat counts
CREATE INDEX idx_bookings_user_booked_at_id
    ON public.bookings (user_id, booked_at DESC, id DESC);

CREATE INDEX idx_bookings_trip_status
    ON public.bookings (trip_id, status);
