package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Outbound repository port for trips.
 * <p>
 * Phase 2 contract (frozen in Stage 1 for Member B's {@code cache/} decorator):
 * <ul>
 *     <li>Cacheable reads: {@link #search(Long, Long, LocalDate, PageQuery)} and {@link #findById(Long)}.</li>
 *     <li>Cache-invalidating writes (evict via {@code TransactionSynchronization.afterCommit}):
 *     {@link #save(Trip)}, {@link #updateAvailableSeats(Long, int)}, and
 *     {@link #deductSeatsIfScheduled(Long, int)}.</li>
 * </ul>
 */
public interface TripRepository {
    /**
     * Phase 2 paginated admin trip listing.
     */
    PageResult<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate, PageQuery pageQuery);

    /**
     * Phase 2 paginated public trip search.
     */
    PageResult<Trip> search(Long originId, Long destinationId, LocalDate departureDate, PageQuery pageQuery);

    /**
     * Phase 1 legacy unpaginated admin listing, retained temporarily during Stage 1 until Stage 2
     * switches controllers/services to {@link #findForAdmin(Long, TripStatus, LocalDate, PageQuery)}.
     */
    @Deprecated(since = "phase2-stage1")
    List<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate);

    Trip save(Trip trip);

    /**
     * Phase 1 legacy unpaginated trip search, retained temporarily during Stage 1 until Stage 2
     * switches controllers/services to {@link #search(Long, Long, LocalDate, PageQuery)}.
     */
    @Deprecated(since = "phase2-stage1")
    List<Trip> search(
            Long originId,
            Long destinationId,
            LocalDate departureDate
    );

    Optional<Trip> findById(Long tripId);

    Optional<Trip> findByIdForUpdate(Long tripId);

    boolean updateAvailableSeats(Long tripId, int seatDelta);

    /**
     * Atomically deducts {@code quantity} seats from a {@code SCHEDULED} trip with sufficient
     * availability and returns its unit price, avoiding extra lazy-load queries while locking.
     */
    Optional<BigDecimal> deductSeatsIfScheduled(Long tripId, int quantity);
}
