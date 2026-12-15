package com.example.busbooking.domain;

import com.example.busbooking.api.dto.common.PageResponse;
import com.example.busbooking.api.dto.trip.TripResponse;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.PageQuery;
import com.example.busbooking.domain.model.PageResult;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PageContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void pageQueryAppliesDefaultsAndComputesOffset() {
        PageQuery defaults = PageQuery.of(null, null);
        assertThat(defaults.page()).isEqualTo(PageQuery.DEFAULT_PAGE);
        assertThat(defaults.size()).isEqualTo(PageQuery.DEFAULT_SIZE);
        assertThat(defaults.offset()).isZero();

        PageQuery custom = PageQuery.of(3, 25);
        assertThat(custom.offset()).isEqualTo(75L);
        assertThat(PageQuery.firstPage()).isEqualTo(new PageQuery(0, 20));
    }

    @Test
    void pageQueryRejectsOutOfRangePageOrSize() {
        assertThatThrownBy(() -> new PageQuery(-1, 20)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> new PageQuery(0, 0)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> new PageQuery(0, -5)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> new PageQuery(0, PageQuery.MAX_SIZE + 1)).isInstanceOf(BusinessException.class);
        assertThat(new PageQuery(0, PageQuery.MAX_SIZE).size()).isEqualTo(PageQuery.MAX_SIZE);
    }

    @Test
    void pageResultComputesMetadataImmutablyAndMapsItems() {
        List<String> mutable = new ArrayList<>(List.of("a", "b"));
        PageResult<String> middlePage = PageResult.of(mutable, new PageQuery(1, 2), 5L);
        mutable.add("c");

        assertThat(middlePage.items()).containsExactly("a", "b");
        assertThat(middlePage.page()).isEqualTo(1);
        assertThat(middlePage.size()).isEqualTo(2);
        assertThat(middlePage.totalElements()).isEqualTo(5L);
        assertThat(middlePage.totalPages()).isEqualTo(3);
        assertThat(middlePage.hasNext()).isTrue();
        assertThat(middlePage.hasPrevious()).isTrue();
        assertThatThrownBy(() -> middlePage.items().add("x")).isInstanceOf(UnsupportedOperationException.class);

        PageResult<Integer> lengths = middlePage.map(String::length);
        assertThat(lengths.items()).containsExactly(1, 1);
        assertThat(lengths.totalElements()).isEqualTo(5L);

        PageResult<String> lastPage = PageResult.of(List.of("e"), new PageQuery(2, 2), 5L);
        assertThat(lastPage.hasNext()).isFalse();
        assertThat(lastPage.hasPrevious()).isTrue();

        PageResult<String> empty = PageResult.empty(PageQuery.firstPage());
        assertThat(empty.items()).isEmpty();
        assertThat(empty.totalPages()).isZero();
        assertThat(empty.hasNext()).isFalse();
        assertThat(empty.hasPrevious()).isFalse();
    }

    @Test
    void domainPaginationModelsDoNotImportSpringData() throws Exception {
        for (String file : List.of("PageQuery.java", "PageResult.java")) {
            String source = Files.readString(Path.of(
                    "src/main/java/com/example/busbooking/domain/model", file));
            assertThat(source)
                    .doesNotContain("org.springframework")
                    .doesNotContain("jakarta.persistence");
        }
    }

    @Test
    void pageResponseAndPageResultRoundTripWithJackson3AndJavaTime() {
        TripResponse trip = new TripResponse(
                10L,
                1L,
                2L,
                new TripResponse.RouteDetails("Ben xe My Dinh", "Ben xe Niem Nghia", 120),
                new TripResponse.VehicleDetails("SLEEPER", 34, "LoadTest Bus Operator 01"),
                "Ben xe My Dinh",
                "Ben xe Niem Nghia",
                "SLEEPER",
                "LoadTest Bus Operator 01",
                LocalDateTime.of(2026, 11, 1, 8, 30),
                LocalDateTime.of(2026, 11, 1, 10, 30),
                new BigDecimal("180000.00"),
                30,
                TripStatus.SCHEDULED
        );
        PageResult<TripResponse> domainPage = PageResult.of(List.of(trip), new PageQuery(0, 20), 1L);
        PageResponse<TripResponse> envelope = PageResponse.from(domainPage);

        String json = objectMapper.writeValueAsString(envelope);
        assertThat(json)
                .contains("\"items\":[")
                .contains("\"page\":0")
                .contains("\"size\":20")
                .contains("\"totalElements\":1")
                .contains("\"totalPages\":1")
                .contains("\"hasNext\":false")
                .contains("\"hasPrevious\":false");

        PageResponse<TripResponse> parsed = objectMapper.readValue(
                json, new TypeReference<PageResponse<TripResponse>>() {});
        assertThat(parsed).isEqualTo(envelope);

        PageResult<Location> locationPage = PageResult.of(
                List.of(new Location(1L, "Ben xe My Dinh", "Ha Noi", "20 Pham Hung")),
                new PageQuery(0, 20),
                1L
        );
        PageResult<Location> parsedLocations = objectMapper.readValue(
                objectMapper.writeValueAsString(locationPage),
                new TypeReference<PageResult<Location>>() {}
        );
        assertThat(parsedLocations).isEqualTo(locationPage);
    }
}
