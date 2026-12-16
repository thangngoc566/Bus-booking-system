package com.example.busbooking.data;

import com.example.busbooking.security.BCryptPasswordHasher;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class LargeSeedContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void largeSeedSqlContainsTargetScaleValidBcryptHashAndSeatConsistencyGate() throws Exception {
        Path seedPath = Path.of("load-tests/datasets/busbooking_seed_large.sql");
        assertThat(seedPath).isRegularFile();

        String sql = Files.readString(seedPath);
        assertThat(sql)
                .contains("generate_series(1, 1000)")
                .contains("generate_series(1, 18200)")
                .contains("generate_series(18201, 18500)")
                .contains("generate_series(18501, 19500)")
                .contains("generate_series(19501, 20000)")
                .contains("generate_series(1, 48500)")
                .contains("generate_series(1, 1500)")
                .contains("Seat consistency gate failed")
                .contains("ANALYZE;");

        Matcher matcher = Pattern.compile("\\$2[aby]\\$10\\$[./A-Za-z0-9]{53}").matcher(sql);
        assertThat(matcher.find()).as("BCrypt hash must be embedded in large seed SQL").isTrue();

        BCryptPasswordHasher hasher = new BCryptPasswordHasher(new BCryptPasswordEncoder(10));
        assertThat(hasher.matches("LoadTest@2026", matcher.group())).isTrue();
    }

    @Test
    void explainBaselineSqlCoversAllTargetPhase2QueriesAndRollsBackWrites() throws Exception {
        Path explainPath = Path.of("load-tests/datasets/explain_baseline.sql");
        assertThat(explainPath).isRegularFile();

        String sql = Files.readString(explainPath);
        assertThat(sql)
                .contains("EXPLAIN (ANALYZE, BUFFERS)")
                .contains("pg_indexes")
                .contains("q1a_trip_search_skip")
                .contains("q2_admin_trips_skip")
                .contains("q4_admin_bookings_skip")
                .contains("RETURNING price")
                .contains("ROLLBACK;");
    }

    @Test
    void exportedLocustFixturesMatchSeedScaleAndPartitions() throws Exception {
        Path fixturesDir = Path.of("load-tests/datasets/fixtures");
        JsonNode searchFilters = objectMapper.readTree(Files.readString(fixturesDir.resolve("search_filters.json")));
        JsonNode tripIds = objectMapper.readTree(Files.readString(fixturesDir.resolve("trip_ids.json")));
        JsonNode cleanBookingIds = objectMapper.readTree(Files.readString(fixturesDir.resolve("booking_clean_trip_ids.json")));
        JsonNode contention10 = objectMapper.readTree(Files.readString(fixturesDir.resolve("contention_trip_ids_10seats.json")));
        JsonNode contention5 = objectMapper.readTree(Files.readString(fixturesDir.resolve("contention_trip_ids_5seats.json")));
        JsonNode users = objectMapper.readTree(Files.readString(fixturesDir.resolve("users_sample_100.json")));
        JsonNode summary = objectMapper.readTree(Files.readString(fixturesDir.resolve("seed_summary.json")));

        assertThat(searchFilters.size()).isEqualTo(100);
        assertThat(tripIds.size()).isEqualTo(500);
        assertThat(cleanBookingIds.size()).isEqualTo(1000);
        assertThat(cleanBookingIds.get(0).asInt()).isEqualTo(18501);
        assertThat(cleanBookingIds.get(999).asInt()).isEqualTo(19500);
        assertThat(contention10.size()).isEqualTo(250);
        assertThat(contention5.size()).isEqualTo(250);
        assertThat(users.get("sample_user_emails").size()).isEqualTo(100);
        assertThat(summary.get("counts").get("trips_total").asInt()).isEqualTo(20000);
        assertThat(summary.get("counts").get("bookings_total").asInt()).isEqualTo(50000);
        assertThat(summary.get("counts").get("routes").asInt()).isEqualTo(50);
        assertThat(summary.get("counts").get("users_role_user").asInt()).isEqualTo(1000);
    }
}
