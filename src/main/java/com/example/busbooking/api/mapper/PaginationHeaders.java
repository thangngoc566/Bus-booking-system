package com.example.busbooking.api.mapper;

import com.example.busbooking.domain.model.PageResult;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import java.util.List;
import java.util.function.Function;

public final class PaginationHeaders {
    private PaginationHeaders() {}

    public static <D, R> ResponseEntity<List<R>> ok(PageResult<D> page, Function<D, R> mapper) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Total-Count", Long.toString(page.totalElements()));
        headers.set("X-Page", Integer.toString(page.page()));
        headers.set("X-Size", Integer.toString(page.size()));
        return ResponseEntity.ok()
                .headers(headers)
                .body(page.items().stream().map(mapper).toList());
    }
}
