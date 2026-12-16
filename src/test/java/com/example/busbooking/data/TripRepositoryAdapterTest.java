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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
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
    @SuppressWarnings("unchecked")
    void search_delegatesToJpaSpecificationWithDepartureAndIdOrder() {
        TripEntity entity = mock(TripEntity.class);
        PageRequest expectedPageable = PageRequest.of(
                1, 20, Sort.by(Sort.Order.asc("departureTime"), Sort.Order.asc("id")));
        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entity), expectedPageable, 21L));
        when(mapper.toDomain(entity)).thenReturn(trip);

        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);
        PageResult<Trip> result = adapter.search(1L, 2L, LocalDate.of(2026, 11, 1), new PageQuery(1, 20));

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAll(any(Specification.class), pageableCaptor.capture());
        assertEquals(expectedPageable, pageableCaptor.getValue());
        assertEquals(List.of(trip), result.items());
        assertEquals(21L, result.totalElements());
        assertEquals(2, result.totalPages());
        assertFalse(result.hasNext());
        assertTrue(result.hasPrevious());
        verify(mapper).toDomain(entity);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findForAdmin_delegatesToJpaSpecificationAndReturnsEmptyPage() {
        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0L));

        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);
        PageResult<Trip> page = adapter.findForAdmin(1L, TripStatus.SCHEDULED, null, new PageQuery(0, 10));

        assertTrue(page.items().isEmpty());
        assertEquals(0L, page.totalElements());
        assertEquals(0, page.totalPages());
        assertFalse(page.hasNext());
        assertFalse(page.hasPrevious());
        verifyNoInteractions(mapper);
    }

    @Test
    void findByIdForUpdate_mapsScalarFieldsOnlyWithoutTriggeringLazyLoads() {
        TripEntity entity = mock(TripEntity.class);
        when(repository.findByIdForUpdate(10L)).thenReturn(Optional.of(entity));
        when(mapper.toDomainWithoutSummaries(entity)).thenReturn(trip);

        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);
        assertEquals(Optional.of(trip), adapter.findByIdForUpdate(10L));

        verify(mapper).toDomainWithoutSummaries(entity);
        verify(mapper, never()).toDomain(any());
    }

    @Test
    void findScalarById_mapsScalarFieldsOnlyWithoutJoiningAssociations() {
        TripEntity entity = mock(TripEntity.class);
        when(repository.findById(10L)).thenReturn(Optional.of(entity));
        when(mapper.toDomainWithoutSummaries(entity)).thenReturn(trip);

        TripRepositoryAdapter adapter = new TripRepositoryAdapter(repository, mapper, jdbcTemplate);
        assertEquals(Optional.of(trip), adapter.findScalarById(10L));

        verify(mapper).toDomainWithoutSummaries(entity);
        verify(mapper, never()).toDomain(any());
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
