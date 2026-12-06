-- Phase 2 performance indexes (non-destructive; V1-V16 remain untouched).
-- Restore deferred foreign-key lookup indexes from V16 and add composite indexes
-- aligned with filtered search, admin listing, and seat/history aggregation queries.
-- Note: idx_trips_route_departure (route_id, departure_time, id) covers route_id FK
-- lookups via B-tree leftmost prefix, avoiding redundant single-column index write cost.

CREATE INDEX IF NOT EXISTS idx_routes_destination_id
    ON routes (destination_id);

CREATE INDEX IF NOT EXISTS idx_vehicles_operator_id
    ON vehicles (operator_id);

CREATE INDEX IF NOT EXISTS idx_trips_vehicle_id
    ON trips (vehicle_id);

CREATE INDEX IF NOT EXISTS idx_trips_route_departure
    ON trips (route_id, departure_time, id);

CREATE INDEX IF NOT EXISTS idx_trips_departure_time
    ON trips (departure_time);

CREATE INDEX IF NOT EXISTS idx_bookings_user_booked_at
    ON bookings (user_id, booked_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_bookings_trip_status
    ON bookings (trip_id, status);
