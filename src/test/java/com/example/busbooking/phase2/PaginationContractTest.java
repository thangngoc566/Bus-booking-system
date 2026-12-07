package com.example.busbooking.phase2;

import com.example.busbooking.api.controller.BookingController;
import com.example.busbooking.api.controller.LocationController;
import com.example.busbooking.api.controller.TripController;
import com.example.busbooking.api.dto.booking.BookingHistoryResponse;
import com.example.busbooking.api.dto.location.LocationResponse;
import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.api.mapper.BookingDtoMapper;
import com.example.busbooking.api.mapper.LocationDtoMapper;
import com.example.busbooking.api.mapper.TripDtoMapper;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.business.service.LocationService;
import com.example.busbooking.business.service.TripService;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaginationContractTest {

    @Test
    void pageRequestSpec_supportsOptionalAndValidatesBounds() {
        assertTrue(PageRequestSpec.ofOptional(null, null).isEmpty());
        assertEquals(new PageRequestSpec(0, 20), PageRequestSpec.ofOptional(0, null).orElseThrow());
        assertEquals(new PageRequestSpec(2, 15), PageRequestSpec.ofOptional(2, 15).orElseThrow());
        assertThrows(BusinessException.class, () -> PageRequestSpec.ofOptional(-1, 10));
        assertThrows(BusinessException.class, () -> PageRequestSpec.ofOptional(0, 0));
        assertThrows(BusinessException.class, () -> PageRequestSpec.ofOptional(0, 201));
    }

    @Test
    void tripController_preservesArrayWithoutParamsAndAddsHeadersWhenPaged() {
        TripService tripService = mock(TripService.class);
        TripDtoMapper mapper = new TripDtoMapper();
        TripController controller = new TripController(tripService, mapper);
        Trip sample = new Trip(1L, 10L, 20L,
                LocalDateTime.of(2027, 1, 1, 8, 0),
                LocalDateTime.of(2027, 1, 1, 11, 0),
                new BigDecimal("150000"), 30, TripStatus.SCHEDULED);

        when(tripService.searchTrips(null, null, null)).thenReturn(List.of(sample));
        var legacy = controller.searchTrips(null, null, null, null, null);
        assertEquals(200, legacy.getStatusCode().value());
        assertFalse(legacy.getHeaders().containsHeader("X-Total-Count"));
        assertEquals(1, legacy.getBody().size());

        PageRequestSpec spec = new PageRequestSpec(1, 5);
        when(tripService.searchTripsPage(null, null, null, spec))
                .thenReturn(new PageResult<>(List.of(sample), 42L, 1, 5));
        var paged = controller.searchTrips(null, null, null, 1, 5);
        assertEquals(200, paged.getStatusCode().value());
        assertEquals("42", paged.getHeaders().getFirst("X-Total-Count"));
        assertEquals("1", paged.getHeaders().getFirst("X-Page"));
        assertEquals("5", paged.getHeaders().getFirst("X-Size"));
        List<TripResponse> body = paged.getBody();
        assertNotNull(body);
        assertEquals(1, body.size());
    }

    @Test
    void locationAndBookingControllers_returnPaginationHeadersOnlyWhenPaged() {
        LocationService locationService = mock(LocationService.class);
        LocationController locationController = new LocationController(locationService, new LocationDtoMapper());
        Location loc = new Location(1L, "My Dinh", "Ha Noi", "20 Pham Hung");
        when(locationService.searchPage("Ha", new PageRequestSpec(0, 10)))
                .thenReturn(new PageResult<>(List.of(loc), 25L, 0, 10));

        var locPaged = locationController.list("Ha", 0, 10);
        assertEquals("25", locPaged.getHeaders().getFirst("X-Total-Count"));
        List<LocationResponse> locBody = locPaged.getBody();
        assertEquals(1, locBody.size());

        BookingService bookingService = mock(BookingService.class);
        BookingController bookingController = new BookingController(bookingService, new BookingDtoMapper());
        var auth = new TestingAuthenticationToken("9", null, "ROLE_USER");
        Booking booking = new Booking(50L, "BK-TEST0050", 9L, 1L, "Alice", "0901234567", 1,
                new BigDecimal("150000"), new BigDecimal("150000"), BookingStatus.CONFIRMED,
                LocalDateTime.of(2027, 1, 1, 10, 0));
        when(bookingService.historyPage(9L, new PageRequestSpec(0, 5)))
                .thenReturn(new PageResult<>(List.of(booking), 11L, 0, 5));

        var bookingPaged = bookingController.history(0, 5, auth);
        assertEquals("11", bookingPaged.getHeaders().getFirst("X-Total-Count"));
        assertEquals("0", bookingPaged.getHeaders().getFirst("X-Page"));
        assertEquals("5", bookingPaged.getHeaders().getFirst("X-Size"));
        List<BookingHistoryResponse> bBody = bookingPaged.getBody();
        assertEquals(1, bBody.size());
    }
}
