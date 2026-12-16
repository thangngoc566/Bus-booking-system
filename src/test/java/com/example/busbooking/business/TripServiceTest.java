package com.example.busbooking.business;

import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.service.TripService;
import com.example.busbooking.domain.exception.ResourceNotFoundException;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TripServiceTest {

    @Mock
    private TripRepository tripRepository;

    @InjectMocks
    private TripService tripService;

    @Test
    void searchTrips_whenTripsExist_shouldReturnMatchingPage() {
        Long originId = 1L;
        Long destinationId = 2L;
        LocalDate departureDate = LocalDate.of(2026, 10, 25);
        PageQuery pageQuery = new PageQuery(0, 20);
        Trip trip = mock(Trip.class);
        PageResult<Trip> expectedPage = PageResult.of(List.of(trip), pageQuery, 1L);

        when(tripRepository.search(originId, destinationId, departureDate, pageQuery))
                .thenReturn(expectedPage);

        PageResult<Trip> actualPage = tripService.searchTrips(
                originId, destinationId, departureDate, pageQuery
        );

        assertEquals(expectedPage, actualPage);
        verify(tripRepository).search(originId, destinationId, departureDate, pageQuery);
    }

    @Test
    void searchTrips_whenNoTripsExist_shouldReturnEmptyPage() {
        Long originId = 1L;
        Long destinationId = 2L;
        LocalDate departureDate = LocalDate.of(2026, 10, 25);
        PageQuery pageQuery = new PageQuery(0, 20);

        when(tripRepository.search(originId, destinationId, departureDate, pageQuery))
                .thenReturn(PageResult.empty(pageQuery));

        PageResult<Trip> result = tripService.searchTrips(
                originId, destinationId, departureDate, pageQuery
        );

        assertTrue(result.items().isEmpty());
        assertEquals(0L, result.totalElements());
        verify(tripRepository).search(originId, destinationId, departureDate, pageQuery);
    }

    @Test
    void searchTrips_whenAllFiltersAndPageAreNull_shouldDelegateNullFiltersWithFirstPage() {
        PageQuery defaultPage = PageQuery.firstPage();
        when(tripRepository.search(null, null, null, defaultPage)).thenReturn(PageResult.empty(defaultPage));

        assertTrue(tripService.searchTrips(null, null, null, null).items().isEmpty());

        verify(tripRepository).search(null, null, null, defaultPage);
        verifyNoMoreInteractions(tripRepository);
    }

    @Test
    void getTripById_whenTripExists_shouldReturnTrip() {
        Long tripId = 10L;
        Trip expectedTrip = mock(Trip.class);

        when(tripRepository.findById(tripId))
                .thenReturn(Optional.of(expectedTrip));

        Trip actualTrip = tripService.getTripById(tripId);

        assertSame(expectedTrip, actualTrip);
        verify(tripRepository).findById(tripId);
    }

    @Test
    void getTripById_whenTripDoesNotExist_shouldThrowResourceNotFoundException() {
        Long tripId = 99L;

        when(tripRepository.findById(tripId))
                .thenReturn(Optional.empty());

        ResourceNotFoundException exception = assertThrows(
                ResourceNotFoundException.class,
                () -> tripService.getTripById(tripId)
        );

        assertEquals("Trip not found with id: 99", exception.getMessage());
        verify(tripRepository).findById(tripId);
    }
}
