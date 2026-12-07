package com.example.busbooking.domain.model;

import java.util.List;

/**
 * Paginated query result preserving plain domain item lists for backward-compatible controllers.
 */
public record PageResult<T>(List<T> items, long totalElements, int page, int size) {
    public PageResult {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static <T> PageResult<T> slice(List<T> all, PageRequestSpec spec) {
        List<T> source = all == null ? List.of() : all;
        int from = (int) Math.min((long) spec.page() * spec.size(), source.size());
        int to = (int) Math.min((long) from + spec.size(), source.size());
        return new PageResult<>(source.subList(from, to), source.size(), spec.page(), spec.size());
    }
}
