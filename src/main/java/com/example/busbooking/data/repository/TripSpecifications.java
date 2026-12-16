package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.RouteEntity;
import com.example.busbooking.data.entity.TripEntity;
import com.example.busbooking.domain.enums.TripStatus;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Dynamic JPA Specifications for {@link TripEntity} replacing the Phase 1
 * {@code (:skipX = true OR ...)} anti-pattern so PostgreSQL uses V17 indexes.
 */
public final class TripSpecifications {

    private TripSpecifications() {
    }

    /**
     * Public trip search specification: always restricts to bookable trips
     * ({@code status = SCHEDULED} and {@code available_seats > 0}) and appends
     * only non-null user filters.
     */
    public static Specification<TripEntity> publicSearch(
            Long originId,
            Long destinationId,
            LocalDate departureDate) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("status"), TripStatus.SCHEDULED));
            predicates.add(cb.greaterThan(root.get("availableSeats"), 0));

            if (originId != null || destinationId != null) {
                Join<TripEntity, RouteEntity> route = root.join("route", JoinType.INNER);
                if (originId != null) {
                    predicates.add(cb.equal(route.get("originId"), originId));
                }
                if (destinationId != null) {
                    predicates.add(cb.equal(route.get("destinationId"), destinationId));
                }
            }

            if (departureDate != null) {
                LocalDateTime start = departureDate.atStartOfDay();
                LocalDateTime end = departureDate.plusDays(1).atStartOfDay();
                predicates.add(cb.greaterThanOrEqualTo(root.get("departureTime"), start));
                predicates.add(cb.lessThan(root.get("departureTime"), end));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /**
     * Admin trip listing specification across all trip states with optional filters.
     */
    public static Specification<TripEntity> adminFilter(
            Long routeId,
            TripStatus status,
            LocalDate departureDate) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (routeId != null) {
                predicates.add(cb.equal(root.get("routeId"), routeId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (departureDate != null) {
                LocalDateTime start = departureDate.atStartOfDay();
                LocalDateTime end = departureDate.plusDays(1).atStartOfDay();
                predicates.add(cb.greaterThanOrEqualTo(root.get("departureTime"), start));
                predicates.add(cb.lessThan(root.get("departureTime"), end));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
