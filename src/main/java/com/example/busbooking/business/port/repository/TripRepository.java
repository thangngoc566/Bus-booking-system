package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Outbound repository port for trips.
 * <p>
 * Phase 2 contract for Member B's {@code cache/} decorator:
 * <ul>
 *     <li>Cacheable reads: {@link #search(Long, Long, LocalDate, PageQuery)} and {@link #findById(Long)}.</li>
 *     <li>Non-cached reads/locks: {@link #findForAdmin(Long, TripStatus, LocalDate, PageQuery)},
 *     {@link #findScalarById(Long)}, and {@link #findByIdForUpdate(Long)}.</li>
 *     <li>Cache-invalidating writes (evict via {@code TransactionSynchronization.afterCommit}):
 *     {@link #save(Trip)}, {@link #updateAvailableSeats(Long, int)}, and
 *     {@link #deductSeatsIfScheduled(Long, int)}.</li>
 * </ul>
 */
public interface TripRepository {
    PageResult<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate, PageQuery pageQuery);

    PageResult<Trip> search(Long originId, Long destinationId, LocalDate departureDate, PageQuery pageQuery);

    Trip save(Trip trip);

    Optional<Trip> findById(Long tripId);

    /**
     * Lightweight single-table scalar lookup without route/vehicle joins or lazy loads,
     * used to classify booking rejection reasons directly against PostgreSQL.
     */
    Optional<Trip> findScalarById(Long tripId);

    /**
     * Locks the trip row ({@code FOR UPDATE}) and maps scalar columns only (zero lazy loads).
     */
    Optional<Trip> findByIdForUpdate(Long tripId);

    boolean updateAvailableSeats(Long tripId, int seatDelta);

    /**
     * Atomically deducts {@code quantity} seats from a {@code SCHEDULED} trip with sufficient
     * availability and returns its unit price.
     */
    Optional<BigDecimal> deductSeatsIfScheduled(Long tripId, int quantity);
}
