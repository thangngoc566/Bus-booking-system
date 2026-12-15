package com.example.busbooking.data;

import com.example.busbooking.data.adapter.TripRepositoryAdapter;
import com.example.busbooking.data.entity.TripEntity;
import com.example.busbooking.data.mapper.TripPersistenceMapper;
import com.example.busbooking.data.repository.SpringDataTripRepository;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import com.example.busbooking.domain.model.Trip;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TripRepositoryAdapterTest {

    @Mock
    private SpringDataTripRepository repository;

    @Mock
    private TripPersistenceMapper mapper;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private Trip trip;

    @Test
    @SuppressWarnings("deprecation")
    void search_withoutDatePassesBothDateBoundsAsNull() {
        when(repository.search(null, 2L, null, null)).thenReturn(List.of());
        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper);

        assertEquals(List.of(), adapter.search(null, 2L, null));

        verify(repository).search(null, 2L, null, null);
        verifyNoInteractions(mapper);
    }

    @Test
    @SuppressWarnings("deprecation")
    void search_withDateUsesHalfOpenWholeDayRange() {
        TripEntity entity = mock(TripEntity.class);
        when(repository.search(eq(1L), eq(2L),
                eq(LocalDate.of(2026, 10, 25).atStartOfDay()),
                eq(LocalDate.of(2026, 10, 26).atStartOfDay())))
                .thenReturn(List.of(entity));
        when(mapper.toDomain(entity)).thenReturn(trip);
        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper);

        assertEquals(List.of(trip), adapter.search(1L, 2L, LocalDate.of(2026, 10, 25)));

        verify(mapper).toDomain(entity);
    }

    @Test
    void search_withPageQueryReturnsDomainPageResult() {
        TripEntity e1 = mock(TripEntity.class);
        TripEntity e2 = mock(TripEntity.class);
        TripEntity e3 = mock(TripEntity.class);
        Trip t1 = mock(Trip.class);
        Trip t2 = mock(Trip.class);
        Trip t3 = mock(Trip.class);
        when(repository.search(1L, 2L, null, null)).thenReturn(List.of(e1, e2, e3));
        when(mapper.toDomain(e1)).thenReturn(t1);
        when(mapper.toDomain(e2)).thenReturn(t2);
        when(mapper.toDomain(e3)).thenReturn(t3);

        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);
        PageResult<Trip> page0 = adapter.search(1L, 2L, null, new PageQuery(0, 2));
        PageResult<Trip> page1 = adapter.search(1L, 2L, null, new PageQuery(1, 2));

        assertEquals(List.of(t1, t2), page0.items());
        assertEquals(3L, page0.totalElements());
        assertEquals(2, page0.totalPages());
        assertTrue(page0.hasNext());
        assertFalse(page0.hasPrevious());

        assertEquals(List.of(t3), page1.items());
        assertFalse(page1.hasNext());
        assertTrue(page1.hasPrevious());
    }

    @Test
    void findForAdmin_withPageQueryReturnsEmptyItemsWhenOffsetPastTotal() {
        when(repository.findForAdmin(1L, TripStatus.SCHEDULED, null, null, false, false, true))
                .thenReturn(List.of());
        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);

        PageResult<Trip> page = adapter.findForAdmin(1L, TripStatus.SCHEDULED, null, new PageQuery(2, 10));

        assertTrue(page.items().isEmpty());
        assertEquals(0L, page.totalElements());
        assertEquals(0, page.totalPages());
        assertFalse(page.hasNext());
        assertTrue(page.hasPrevious());
    }

    @Test
    @SuppressWarnings("unchecked")
    void deductSeatsIfScheduled_returnsUnitPriceWhenUpdatedAndEmptyWhenRejected() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(2), eq(18501L), eq(2)))
                .thenReturn(List.of(new BigDecimal("200000.00")));
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(5), eq(18501L), eq(5)))
                .thenReturn(List.of());

        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);

        assertEquals(Optional.of(new BigDecimal("200000.00")), adapter.deductSeatsIfScheduled(18501L, 2));
        assertEquals(Optional.empty(), adapter.deductSeatsIfScheduled(18501L, 5));
        assertEquals(Optional.empty(), adapter.deductSeatsIfScheduled(18501L, 0));
        assertEquals(Optional.empty(), adapter.deductSeatsIfScheduled(null, 1));
    }
}
