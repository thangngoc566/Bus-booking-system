package com.example.busbooking.domain.model;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Pure-domain pagination result independent of Spring Data {@code Page}.
 * Backed by an immutable Java record so Jackson 3 and Redis cache serializers
 * can handle it without framework coupling in the business layer.
 */
public record PageResult<T>(
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext,
        boolean hasPrevious
) {
    public PageResult {
        Objects.requireNonNull(items, "items must not be null");
        items = List.copyOf(items);
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be >= 1");
        }
        if (totalElements < 0) {
            throw new IllegalArgumentException("totalElements must be >= 0");
        }
        if (totalPages < 0) {
            throw new IllegalArgumentException("totalPages must be >= 0");
        }
    }

    public static <T> PageResult<T> of(List<T> items, PageQuery query, long totalElements) {
        Objects.requireNonNull(items, "items must not be null");
        Objects.requireNonNull(query, "query must not be null");
        if (totalElements < 0) {
            throw new IllegalArgumentException("totalElements must be >= 0");
        }
        int totalPages = totalElements == 0L
                ? 0
                : Math.toIntExact((totalElements + query.size() - 1L) / query.size());
        boolean hasNext = (long) (query.page() + 1) * query.size() < totalElements;
        boolean hasPrevious = query.page() > 0;
        return new PageResult<>(
                items,
                query.page(),
                query.size(),
                totalElements,
                totalPages,
                hasNext,
                hasPrevious
        );
    }

    public static <T> PageResult<T> empty(PageQuery query) {
        return of(List.of(), query, 0L);
    }

    public <R> PageResult<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper must not be null");
        List<R> mapped = items.stream().<R>map(mapper).toList();
        return new PageResult<>(
                mapped,
                page,
                size,
                totalElements,
                totalPages,
                hasNext,
                hasPrevious
        );
    }
}
