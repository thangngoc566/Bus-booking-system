package com.example.busbooking.business;

import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AdminBookingServiceTest {
    BookingRepository repository = mock(BookingRepository.class);
    BookingService service = new BookingService(repository, mock(TripRepository.class));

    @Test void filtersAreDelegatedAndResultsAreNotRestrictedToCurrentUser() {
        Booking booking = mock(Booking.class);
        PageQuery pageQuery = new PageQuery(0, 20);
        when(repository.findForAdmin(7L, 9L, BookingStatus.CONFIRMED, pageQuery))
                .thenReturn(PageResult.of(List.of(booking), pageQuery, 1L));
        assertThat(service.listForAdmin(7L, 9L, BookingStatus.CONFIRMED, pageQuery).items()).containsExactly(booking);
        verify(repository).findForAdmin(7L, 9L, BookingStatus.CONFIRMED, pageQuery);
    }

    @Test void noFiltersRequestsBookingsAcrossAllUsers() {
        PageQuery defaultPage = PageQuery.firstPage();
        when(repository.findForAdmin(null, null, null, defaultPage)).thenReturn(PageResult.empty(defaultPage));
        assertThat(service.listForAdmin(null, null, null, null).items()).isEmpty();
        verify(repository).findForAdmin(null, null, null, defaultPage);
    }
}
