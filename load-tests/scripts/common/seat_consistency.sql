SELECT COUNT(*) AS trips_with_incorrect_seat_balance
FROM trips t
JOIN vehicles v ON v.id = t.vehicle_id
LEFT JOIN (
    SELECT trip_id, COALESCE(SUM(quantity), 0) AS confirmed_seats
    FROM bookings
    WHERE status = 'CONFIRMED'
    GROUP BY trip_id
) b ON b.trip_id = t.id
WHERE t.available_seats < 0
   OR t.available_seats + COALESCE(b.confirmed_seats, 0) <> v.seat_capacity;
