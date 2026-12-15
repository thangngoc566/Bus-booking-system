package com.example.busbooking.api.dto.common;

import com.example.busbooking.domain.model.PageResult;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Standardized HTTP JSON envelope for Phase 2 paginated list endpoints.
 * Uses {@code items} as the collection key so clients and Locust helpers parse it consistently.
 */
public record PageResponse<T>(
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext,
        boolean hasPrevious
) {
    public PageResponse {
        Objects.requireNonNull(items, "items must not be null");
        items = List.copyOf(items);
    }

    public static <T> PageResponse<T> from(PageResult<T> result) {
        Objects.requireNonNull(result, "result must not be null");
        return new PageResponse<>(
                result.items(),
                result.page(),
                result.size(),
                result.totalElements(),
                result.totalPages(),
                result.hasNext(),
                result.hasPrevious()
        );
    }

    public static <S, T> PageResponse<T> from(PageResult<S> result, Function<? super S, ? extends T> mapper) {
        Objects.requireNonNull(result, "result must not be null");
        Objects.requireNonNull(mapper, "mapper must not be null");
        return from(result.map(mapper));
    }
}
