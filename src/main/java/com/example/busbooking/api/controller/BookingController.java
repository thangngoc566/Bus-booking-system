package com.example.busbooking.api.controller;

import com.example.busbooking.api.dto.booking.*;
import com.example.busbooking.api.mapper.BookingDtoMapper;
import com.example.busbooking.api.mapper.PaginationHeaders;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api")
@SecurityRequirement(name = "bearerAuth")
public class BookingController {
    private final BookingService bookingService;
    private final BookingDtoMapper mapper;

    public BookingController(BookingService bookingService, BookingDtoMapper mapper) {
        this.bookingService = bookingService;
        this.mapper = mapper;
    }

    public ResponseEntity<BookingResponse> create(BookingRequest request, Authentication authentication) {
        return create(request, null, authentication);
    }

    @PostMapping("/bookings")
    @Operation(summary = "Create a booking for the authenticated user")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Booking created"),
            @ApiResponse(responseCode = "409", description = "Insufficient seats, invalid trip state, or Idempotency-Key conflict",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Booking write bulkhead busy",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<BookingResponse> create(@Valid @RequestBody BookingRequest request,
                                                  @Parameter(in = ParameterIn.HEADER, name = "Idempotency-Key", required = false,
                                                          description = "Optional client key (max 128 chars) for safe booking retries")
                                                  @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                  Authentication authentication) {
        Long userId = userId(authentication);
        var booking = (idempotencyKey == null || idempotencyKey.isBlank())
                ? bookingService.create(userId, request.tripId(), request.passengerName(),
                        request.passengerPhone(), request.quantity())
                : bookingService.create(userId, request.tripId(), request.passengerName(),
                        request.passengerPhone(), request.quantity(), idempotencyKey);
        return ResponseEntity.status(201).body(mapper.toResponse(booking));
    }

    @GetMapping("/bookings/{bookingId}")
    public BookingResponse get(@PathVariable Long bookingId, Authentication authentication) {
        Long userId = userId(authentication);
        return mapper.toResponse(bookingService.get(userId, isAdmin(authentication), bookingId));
    }

    @DeleteMapping("/bookings/{bookingId}")
    public BookingResponse cancel(@PathVariable Long bookingId, Authentication authentication) {
        Long userId = userId(authentication);
        return mapper.toResponse(bookingService.cancel(userId, isAdmin(authentication), bookingId));
    }

    public List<BookingHistoryResponse> history(Authentication authentication) {
        return bookingService.history(userId(authentication)).stream()
                .map(mapper::toHistoryResponse).toList();
    }

    @GetMapping("/users/me/bookings")
    public ResponseEntity<List<BookingHistoryResponse>> history(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            Authentication authentication) {
        Long uid = userId(authentication);
        var spec = PageRequestSpec.ofOptional(page, size);
        if (spec.isEmpty()) {
            return ResponseEntity.ok(bookingService.history(uid).stream()
                    .map(mapper::toHistoryResponse).toList());
        }
        return PaginationHeaders.ok(bookingService.historyPage(uid, spec.get()), mapper::toHistoryResponse);
    }

    private Long userId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ForbiddenOperationException("Authentication is required");
        }
        try {
            return Long.valueOf(authentication.getName());
        } catch (NumberFormatException ex) {
            throw new ForbiddenOperationException("Authenticated principal must contain a numeric user id");
        }
    }

    private boolean isAdmin(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ADMIN".equals(a.getAuthority())
                        || "ROLE_SUPER_ADMIN".equals(a.getAuthority()) || "SUPER_ADMIN".equals(a.getAuthority()));
    }
}
