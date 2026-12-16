package com.example.busbooking.business;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.result.BookingCreationResult;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.DuplicateIdempotencyKeyException;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.exception.IdempotencyConflictException;
import com.example.busbooking.domain.exception.InsufficientSeatsException;
import com.example.busbooking.domain.exception.ResourceNotFoundException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.model.VehicleSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final Long USER_ID = 1L;
    private static final Long TRIP_ID = 10L;
    private static final Long BOOKING_ID = 100L;

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private TripRepository tripRepository;

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        bookingService = new BookingService(bookingRepository, tripRepository);
    }

    @Test
    void create_whenValid_shouldAtomicallyDeductSeatsAndSaveConfirmedBooking() {
        when(tripRepository.deductSeatsIfScheduled(TRIP_ID, 2))
                .thenReturn(Optional.of(new BigDecimal("150000")));

        Booking savedBooking = mock(Booking.class);
        when(bookingRepository.save(any(Booking.class))).thenReturn(savedBooking);

        Booking result = bookingService.create(USER_ID, TRIP_ID, "Nguyen Van A", "0901234567", 2);

        assertSame(savedBooking, result);
        ArgumentCaptor<Booking> captor = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepository).save(captor.capture());
        Booking newBooking = captor.getValue();
        assertEquals(USER_ID, newBooking.getUserId());
        assertEquals(TRIP_ID, newBooking.getTripId());
        assertEquals(2, newBooking.getQuantity());
        assertEquals(new BigDecimal("150000"), newBooking.getUnitPrice());
        assertEquals(new BigDecimal("300000"), newBooking.getTotalAmount());
        assertEquals(BookingStatus.CONFIRMED, newBooking.getStatus());
        assertNull(newBooking.getIdempotencyKey());
        assertNotNull(newBooking.getBookingCode());
        assertTrue(newBooking.getBookingCode().startsWith("BK-"));
        verify(tripRepository).deductSeatsIfScheduled(TRIP_ID, 2);
        verify(tripRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void create_whenQuantityIsZero_shouldRejectWithoutAccessingDatabase() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "A", "0901234567", 0));

        assertEquals("Quantity must be greater than zero", exception.getMessage());
        verifyNoInteractions(tripRepository, bookingRepository);
    }

    @Test
    void create_whenBlankOrOverlongIdempotencyKey_shouldRejectWithoutAccessingDatabase() {
        assertThrows(BusinessException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "A", "0901234567", 1, "   "));
        assertThrows(BusinessException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "A", "0901234567", 1, "k".repeat(129)));
        verifyNoInteractions(tripRepository, bookingRepository);
    }

    @Test
    void create_whenIdempotencyKeyAlreadyExistsWithMatchingPayload_shouldReplayWithoutTouchingSeats() {
        Booking existing = new Booking(BOOKING_ID, "BK-EXISTING", USER_ID, TRIP_ID,
                "Nguyen Van A", "0901234567", 2, new BigDecimal("150000"), new BigDecimal("300000"),
                BookingStatus.CONFIRMED, LocalDateTime.now(), "idem-key-1");
        when(bookingRepository.findByUserIdAndIdempotencyKey(USER_ID, "idem-key-1"))
                .thenReturn(Optional.of(existing));

        BookingCreationResult result = bookingService.create(
                USER_ID, TRIP_ID, "Nguyen Van A", "0901234567", 2, "  idem-key-1  ");

        assertTrue(result.replayed());
        assertSame(existing, result.booking());
        verifyNoInteractions(tripRepository);
        verify(bookingRepository, never()).save(any());
    }

    @Test
    void create_whenIdempotencyKeyReusedWithDifferentPayload_shouldThrowConflict() {
        Booking existing = new Booking(BOOKING_ID, "BK-EXISTING", USER_ID, TRIP_ID,
                "Nguyen Van A", "0901234567", 2, new BigDecimal("150000"), new BigDecimal("300000"),
                BookingStatus.CONFIRMED, LocalDateTime.now(), "idem-key-1");
        when(bookingRepository.findByUserIdAndIdempotencyKey(USER_ID, "idem-key-1"))
                .thenReturn(Optional.of(existing));

        assertThrows(IdempotencyConflictException.class, () -> bookingService.create(
                USER_ID, TRIP_ID, "Nguyen Van A", "0901234567", 3, "idem-key-1"));
        verifyNoInteractions(tripRepository);
    }

    @Test
    void create_whenConcurrentDuplicateIdempotencyKeyOccurs_shouldReplayCommittedBooking() {
        Booking committed = new Booking(BOOKING_ID, "BK-COMMITTED", USER_ID, TRIP_ID,
                "Nguyen Van A", "0901234567", 1, new BigDecimal("150000"), new BigDecimal("150000"),
                BookingStatus.CONFIRMED, LocalDateTime.now(), "race-key");
        when(bookingRepository.findByUserIdAndIdempotencyKey(USER_ID, "race-key"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(committed));
        when(tripRepository.deductSeatsIfScheduled(TRIP_ID, 1))
                .thenReturn(Optional.of(new BigDecimal("150000")));
        when(bookingRepository.save(any(Booking.class)))
                .thenThrow(new DuplicateIdempotencyKeyException("race-key"));

        BookingCreationResult result = bookingService.create(
                USER_ID, TRIP_ID, "Nguyen Van A", "0901234567", 1, "race-key");

        assertTrue(result.replayed());
        assertSame(committed, result.booking());
    }

    @Test
    void create_whenTripDoesNotExist_shouldThrowNotFound() {
        when(tripRepository.deductSeatsIfScheduled(TRIP_ID, 1)).thenReturn(Optional.empty());
        when(tripRepository.findScalarById(TRIP_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "A", "0901234567", 1));
        verifyNoInteractions(bookingRepository);
    }

    @Test
    void create_whenTripIsNotScheduled_shouldReject() {
        Trip trip = mock(Trip.class);
        when(tripRepository.deductSeatsIfScheduled(TRIP_ID, 1)).thenReturn(Optional.empty());
        when(tripRepository.findScalarById(TRIP_ID)).thenReturn(Optional.of(trip));
        when(trip.getStatus()).thenReturn(TripStatus.CANCELLED);

        assertThrows(BusinessException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "A", "0901234567", 1));
        verifyNoInteractions(bookingRepository);
    }

    @Test
    void create_whenNotEnoughSeats_shouldReject() {
        Trip trip = mock(Trip.class);
        when(tripRepository.deductSeatsIfScheduled(TRIP_ID, 2)).thenReturn(Optional.empty());
        when(tripRepository.findScalarById(TRIP_ID)).thenReturn(Optional.of(trip));
        when(trip.getStatus()).thenReturn(TripStatus.SCHEDULED);

        assertThrows(InsufficientSeatsException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "A", "0901234567", 2));
        verifyNoInteractions(bookingRepository);
    }

    @Test
    void get_whenOwnerRequestsBooking_shouldReturnBooking() {
        Booking booking = mock(Booking.class);
        when(bookingRepository.findById(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(USER_ID);

        assertSame(booking, bookingService.get(USER_ID, false, BOOKING_ID));
    }

    @Test
    void get_whenAnotherUserRequestsBooking_shouldThrowForbidden() {
        Booking booking = mock(Booking.class);
        when(bookingRepository.findById(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(2L);

        assertThrows(ForbiddenOperationException.class,
                () -> bookingService.get(USER_ID, false, BOOKING_ID));
    }

    @Test
    void get_whenAdminRequestsBooking_shouldReturnBooking() {
        Booking booking = mock(Booking.class);
        when(bookingRepository.findById(BOOKING_ID)).thenReturn(Optional.of(booking));

        assertSame(booking, bookingService.get(USER_ID, true, BOOKING_ID));
    }

    @Test
    void history_shouldReturnPagedUserBookings() {
        PageQuery pageQuery = new PageQuery(0, 20);
        PageResult<Booking> expected = PageResult.of(List.of(mock(Booking.class), mock(Booking.class)), pageQuery, 2L);
        when(bookingRepository.findByUserId(USER_ID, pageQuery)).thenReturn(expected);

        assertSame(expected, bookingService.history(USER_ID, pageQuery));
        verify(bookingRepository).findByUserId(USER_ID, pageQuery);
    }

    @Test
    void cancel_whenOwnerCancelsConfirmedBooking_shouldRestoreSeatsAndUpdateStatus() {
        Booking booking = mock(Booking.class);
        Trip trip = mock(Trip.class);
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(USER_ID);
        when(booking.getStatus()).thenReturn(BookingStatus.CONFIRMED);
        when(booking.getTripId()).thenReturn(TRIP_ID);
        when(booking.getQuantity()).thenReturn(2);
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(trip.getVehicle()).thenReturn(null);
        when(tripRepository.updateAvailableSeats(TRIP_ID, 2)).thenReturn(true);
        Booking cancelledBooking = mock(Booking.class);
        when(bookingRepository.updateStatus(BOOKING_ID, BookingStatus.CANCELLED))
                .thenReturn(cancelledBooking);

        Booking result = bookingService.cancel(USER_ID, false, BOOKING_ID);

        assertSame(cancelledBooking, result);
        verify(tripRepository).updateAvailableSeats(TRIP_ID, 2);
        verify(bookingRepository).updateStatus(BOOKING_ID, BookingStatus.CANCELLED);
    }

    @Test
    void cancel_whenNotOwner_shouldThrowForbiddenAndNotRestoreSeats() {
        Booking booking = mock(Booking.class);
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(2L);

        assertThrows(ForbiddenOperationException.class,
                () -> bookingService.cancel(USER_ID, false, BOOKING_ID));
        verifyNoInteractions(tripRepository);
        verify(bookingRepository, never()).updateStatus(anyLong(), any(BookingStatus.class));
    }

    @Test
    void cancel_whenAlreadyCancelled_shouldReject() {
        Booking booking = mock(Booking.class);
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(USER_ID);
        when(booking.getStatus()).thenReturn(BookingStatus.CANCELLED);

        assertThrows(BusinessException.class,
                () -> bookingService.cancel(USER_ID, false, BOOKING_ID));
        verifyNoInteractions(tripRepository);
        verify(bookingRepository, never()).updateStatus(anyLong(), any(BookingStatus.class));
    }

    @Test
    void cancel_whenSeatRestoreFails_shouldRejectWithoutUpdatingBooking() {
        Booking booking = mock(Booking.class);
        Trip trip = mock(Trip.class);
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(USER_ID);
        when(booking.getStatus()).thenReturn(BookingStatus.CONFIRMED);
        when(booking.getTripId()).thenReturn(TRIP_ID);
        when(booking.getQuantity()).thenReturn(2);
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(trip.getVehicle()).thenReturn(null);
        when(tripRepository.updateAvailableSeats(TRIP_ID, 2)).thenReturn(false);

        assertThrows(BusinessException.class,
                () -> bookingService.cancel(USER_ID, false, BOOKING_ID));
        verify(bookingRepository, never()).updateStatus(anyLong(), any(BookingStatus.class));
    }

    @Test
    void cancel_whenRestoringWouldExceedVehicleCapacity_shouldRejectWithoutUpdating() {
        Booking booking = mock(Booking.class);
        Trip trip = mock(Trip.class);
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(booking));
        when(booking.getUserId()).thenReturn(USER_ID);
        when(booking.getStatus()).thenReturn(BookingStatus.CONFIRMED);
        when(booking.getTripId()).thenReturn(TRIP_ID);
        when(booking.getQuantity()).thenReturn(2);
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(trip.getAvailableSeats()).thenReturn(9);
        when(trip.getVehicle()).thenReturn(new VehicleSummary("SLEEPER", 10, "Operator"));

        assertThrows(BusinessException.class,
                () -> bookingService.cancel(USER_ID, false, BOOKING_ID));

        verify(tripRepository, never()).updateAvailableSeats(anyLong(), anyInt());
        verify(bookingRepository, never()).updateStatus(anyLong(), any(BookingStatus.class));
    }
}
