package com.example.busbooking.domain.model;

import com.example.busbooking.domain.exception.BusinessException;
import java.util.Optional;

/**
 * Validated pagination request parameters when optional paging is requested.
 */
public record PageRequestSpec(int page, int size) {
    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 200;

    public PageRequestSpec {
        if (page < 0) {
            throw new BusinessException("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new BusinessException("size must be between 1 and " + MAX_SIZE);
        }
    }

    public static Optional<PageRequestSpec> ofOptional(Integer page, Integer size) {
        if (page == null && size == null) {
            return Optional.empty();
        }
        return Optional.of(new PageRequestSpec(
                page == null ? DEFAULT_PAGE : page,
                size == null ? DEFAULT_SIZE : size
        ));
    }
}
