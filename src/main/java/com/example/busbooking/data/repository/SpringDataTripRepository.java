package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.TripEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface SpringDataTripRepository
        extends JpaRepository<TripEntity, Long>, JpaSpecificationExecutor<TripEntity> {

    @Override
    @EntityGraph(attributePaths = {"route", "route.origin", "route.destination", "vehicle", "vehicle.operator"})
    Page<TripEntity> findAll(Specification<TripEntity> spec, Pageable pageable);

    @Query("""
        SELECT t
        FROM TripEntity t
        JOIN FETCH t.route r
        JOIN FETCH r.origin
        JOIN FETCH r.destination
        JOIN FETCH t.vehicle v
        JOIN FETCH v.operator
        WHERE t.id = :tripId
        """)
    Optional<TripEntity> findDetailedById(@Param("tripId") Long tripId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    // Lock the root row without joining associations; TripRepositoryAdapter maps scalar fields
    // only so zero lazy-load SELECTs run while the row lock is held.
    @Query("""
        SELECT t
        FROM TripEntity t
        WHERE t.id = :tripId
        """)
    Optional<TripEntity> findByIdForUpdate(@Param("tripId") Long tripId);

    @Modifying
    @Query("""
        UPDATE TripEntity t
        SET t.availableSeats = t.availableSeats + :seatDelta
        WHERE t.id = :tripId
          AND t.availableSeats + :seatDelta >= 0
          AND t.availableSeats + :seatDelta <= (
              SELECT v.seatCapacity FROM VehicleEntity v WHERE v.id = t.vehicleId
          )
        """)
    int updateAvailableSeats(
            @Param("tripId") Long tripId,
            @Param("seatDelta") int seatDelta
    );
}
