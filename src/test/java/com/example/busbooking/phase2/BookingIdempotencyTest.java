package com.example.busbooking.phase2;

import com.example.busbooking.api.controller.BookingController;
import com.example.busbooking.api.dto.booking.BookingRequest;
import com.example.busbooking.api.mapper.BookingDtoMapper;
import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.repository.BookingIdempotencyRepository;
import com.example.busbooking.business.port.repository.BookingIdempotencyRepository.IdempotencyRecord;
import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.IdempotencyConflictException;
import com.example.busbooking.domain.exception.InvalidAuthInputException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.exception.ApiErrorWriter;
import com.example.busbooking.exception.ErrorResponse;
import com.example.busbooking.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.web.context.request.ServletWebRequest;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingIdempotencyTest {

    private static final Instant NOW = Instant.parse("2027-01-01T10:00:00Z");

    @Test
    void sameKeyAndSamePayload_replaysStoredBookingWithoutDeductingSeatsTwice() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        TripRepository tripRepo = mock(TripRepository.class);
        CacheInvalidationPublisher invalidation = mock(CacheInvalidationPublisher.class);
        InMemoryIdempotencyRepo idemRepo = new InMemoryIdempotencyRepo();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        BookingService service = new BookingService(
                bookingRepo, tripRepo, invalidation, idemRepo, BulkheadExecutor.noOp(), clock);

        Booking created = new Booking(101L, "BK-101", 7L, 15L, "Nguyen Van A", "0901234567",
                2, new BigDecimal("150000"), new BigDecimal("300000"),
                BookingStatus.CONFIRMED, LocalDateTime.of(2027, 1, 1, 10, 0));
        Trip trip = new Trip(15L, 1L, 1L, LocalDateTime.of(2027, 1, 2, 8, 0),
                LocalDateTime.of(2027, 1, 2, 11, 0), new BigDecimal("150000"), 10, TripStatus.SCHEDULED);
        when(tripRepo.findByIdForUpdate(15L)).thenReturn(Optional.of(trip));
        when(tripRepo.updateAvailableSeats(15L, -2)).thenReturn(true);
        when(bookingRepo.save(any())).thenReturn(created);
        when(bookingRepo.findById(101L)).thenReturn(Optional.of(created));

        Booking first = service.create(7L, 15L, "Nguyen Van A", "0901234567", 2, "key-123");
        Booking replay = service.create(7L, 15L, "Nguyen Van A", "0901234567", 2, "key-123");

        assertEquals(101L, first.getId());
        assertEquals(101L, replay.getId());
        verify(tripRepo, times(1)).updateAvailableSeats(15L, -2);
        verify(bookingRepo, times(1)).save(any());
    }

    @Test
    void sameKeyAndDifferentPayload_throwsIdempotencyConflictException() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        TripRepository tripRepo = mock(TripRepository.class);
        InMemoryIdempotencyRepo idemRepo = new InMemoryIdempotencyRepo();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        BookingService service = new BookingService(
                bookingRepo, tripRepo, CacheInvalidationPublisher.noOp(), idemRepo, BulkheadExecutor.noOp(), clock);

        Booking created = new Booking(101L, "BK-101", 7L, 15L, "Nguyen Van A", "0901234567",
                1, new BigDecimal("150000"), new BigDecimal("150000"),
                BookingStatus.CONFIRMED, LocalDateTime.of(2027, 1, 1, 10, 0));
        Trip trip = new Trip(15L, 1L, 1L, LocalDateTime.of(2027, 1, 2, 8, 0),
                LocalDateTime.of(2027, 1, 2, 11, 0), new BigDecimal("150000"), 10, TripStatus.SCHEDULED);
        when(tripRepo.findByIdForUpdate(15L)).thenReturn(Optional.of(trip));
        when(tripRepo.updateAvailableSeats(15L, -1)).thenReturn(true);
        when(bookingRepo.save(any())).thenReturn(created);

        service.create(7L, 15L, "Nguyen Van A", "0901234567", 1, "key-conflict");

        assertThrows(IdempotencyConflictException.class,
                () -> service.create(7L, 15L, "Nguyen Van A", "0901234567", 2, "key-conflict"));
        verify(tripRepo, times(1)).updateAvailableSeats(anyLong(), anyInt());
    }

    @Test
    void expiredKeyAllowsFreshBookingAndTooLongKeyThrows400() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        TripRepository tripRepo = mock(TripRepository.class);
        BookingIdempotencyRepository idemRepo = mock(BookingIdempotencyRepository.class);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        BookingService service = new BookingService(
                bookingRepo, tripRepo, CacheInvalidationPublisher.noOp(), idemRepo, BulkheadExecutor.noOp(), clock);

        when(idemRepo.findByUserIdAndKey(7L, "expired-key")).thenReturn(Optional.of(
                new IdempotencyRecord(7L, "expired-key", "old-hash", 88L, NOW.minusSeconds(10))));
        Booking fresh = new Booking(202L, "BK-202", 7L, 15L, "Alice", "0901234567", 1,
                new BigDecimal("150000"), new BigDecimal("150000"),
                BookingStatus.CONFIRMED, LocalDateTime.of(2027, 1, 1, 10, 0));
        Trip trip = new Trip(15L, 1L, 1L, LocalDateTime.of(2027, 1, 2, 8, 0),
                LocalDateTime.of(2027, 1, 2, 11, 0), new BigDecimal("150000"), 10, TripStatus.SCHEDULED);
        when(tripRepo.findByIdForUpdate(15L)).thenReturn(Optional.of(trip));
        when(tripRepo.updateAvailableSeats(15L, -1)).thenReturn(true);
        when(bookingRepo.save(any())).thenReturn(fresh);

        Booking result = service.create(7L, 15L, "Alice", "0901234567", 1, "expired-key");
        assertEquals(202L, result.getId());
        verify(idemRepo).saveOrReplace(eq(7L), eq("expired-key"), anyString(), eq(202L), any(), any());

        String oversized = "x".repeat(129);
        assertThrows(InvalidAuthInputException.class,
                () -> service.create(7L, 15L, "Alice", "0901234567", 1, oversized));
    }

    @Test
    void bookingControllerAndExceptionHandler_mapHeaderAnd409Response() {
        BookingService service = mock(BookingService.class);
        BookingController controller = new BookingController(service, new BookingDtoMapper());
        var auth = new TestingAuthenticationToken("7", null, "ROLE_USER");
        Booking created = new Booking(1L, "BK-001", 7L, 15L, "Alice", "0901234567", 1,
                new BigDecimal("150000"), new BigDecimal("150000"),
                BookingStatus.CONFIRMED, LocalDateTime.of(2027, 1, 1, 10, 0));
        when(service.create(7L, 15L, "Alice", "0901234567", 1, "abc-123")).thenReturn(created);

        var response = controller.create(new BookingRequest(15L, "Alice", "0901234567", 1), "abc-123", auth);
        assertEquals(201, response.getStatusCode().value());
        assertEquals(1L, response.getBody().id());

        GlobalExceptionHandler handler = new GlobalExceptionHandler(
                new ApiErrorWriter(new tools.jackson.databind.ObjectMapper(), Clock.systemUTC()));
        var req = new ServletWebRequest(new MockHttpServletRequest("POST", "/api/bookings"));
        var err = handler.idempotencyConflict(new IdempotencyConflictException("Mismatch"), req);
        assertEquals(409, err.getStatusCode().value());
        assertEquals("IDEMPOTENCY_KEY_CONFLICT", ((ErrorResponse) err.getBody()).error());
    }

    private static final class InMemoryIdempotencyRepo implements BookingIdempotencyRepository {
        private IdempotencyRecord stored;

        @Override
        public Optional<IdempotencyRecord> findByUserIdAndKey(Long userId, String key) {
            if (stored != null && stored.userId().equals(userId) && stored.key().equals(key)) {
                return Optional.of(stored);
            }
            return Optional.empty();
        }

        @Override
        public void saveOrReplace(Long userId, String key, String requestHash, Long bookingId,
                                  Instant createdAt, Instant expiresAt) {
            this.stored = new IdempotencyRecord(userId, key, requestHash, bookingId, expiresAt);
        }
    }
}
