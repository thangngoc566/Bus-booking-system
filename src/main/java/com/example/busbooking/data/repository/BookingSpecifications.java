package com.example.busbooking.data.repository;

import com.example.busbooking.data.entity.BookingEntity;
import com.example.busbooking.domain.enums.BookingStatus;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;

/**
 * Dynamic JPA Specifications for {@link BookingEntity} replacing the Phase 1
 * {@code (:skipX = true OR ...)} anti-pattern so PostgreSQL uses V17 booking indexes.
 */
public final class BookingSpecifications {

    private BookingSpecifications() {
    }

    public static Specification<BookingEntity> adminFilter(
            Long userId,
            Long tripId,
            BookingStatus status) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (userId != null) {
                predicates.add(cb.equal(root.get("userId"), userId));
            }
            if (tripId != null) {
                predicates.add(cb.equal(root.get("tripId"), tripId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
