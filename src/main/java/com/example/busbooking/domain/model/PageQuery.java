package com.example.busbooking.domain.model;

import com.example.busbooking.domain.exception.BusinessException;

/**
 * Pure-domain pagination query independent of Spring Data {@code Pageable}.
 * Uses 0-based page indexing and enforces a strict maximum page size cap.
 */
public record PageQuery(int page, int size) {
    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public PageQuery {
        if (page < 0) {
            throw new BusinessException("Page index must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new BusinessException("Page size must be between 1 and " + MAX_SIZE);
        }
    }

    public static PageQuery of(Integer page, Integer size) {
        return new PageQuery(
                page == null ? DEFAULT_PAGE : page,
                size == null ? DEFAULT_SIZE : size
        );
    }

    public static PageQuery firstPage() {
        return new PageQuery(DEFAULT_PAGE, DEFAULT_SIZE);
    }

    public long offset() {
        return (long) page * size;
    }
}
