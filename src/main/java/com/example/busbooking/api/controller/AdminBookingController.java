package com.example.busbooking.api.controller;

import com.example.busbooking.api.dto.booking.BookingResponse;
import com.example.busbooking.api.mapper.BookingDtoMapper;
import com.example.busbooking.api.mapper.PaginationHeaders;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.model.PageRequestSpec;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/admin/bookings")
@SecurityRequirement(name = "bearerAuth")
public class AdminBookingController {
    private final BookingService service;
    private final BookingDtoMapper mapper;

    public AdminBookingController(BookingService service, BookingDtoMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @GetMapping
    @Operation(summary = "List bookings across all users with optional filters")
    public ResponseEntity<List<BookingResponse>> list(@RequestParam(required = false) Long userId,
                                                      @RequestParam(required = false) Long tripId,
                                                      @RequestParam(required = false) BookingStatus status,
                                                      @RequestParam(required = false) Integer page,
                                                      @RequestParam(required = false) Integer size) {
        var spec = PageRequestSpec.ofOptional(page, size);
        if (spec.isEmpty()) {
            return ResponseEntity.ok(service.listForAdmin(userId, tripId, status).stream()
                    .map(mapper::toResponse).toList());
        }
        return PaginationHeaders.ok(service.listForAdminPage(userId, tripId, status, spec.get()),
                mapper::toResponse);
    }
}
