package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that docs/openapi.json documents all Phase 2 pagination, idempotency,
 * rate-limit, and lock-timeout HTTP contracts consolidated from A, B, and C.
 */
class OpenApiSnapshotContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void openapiJsonIncludesPhase2PaginatedSchemasAndBookingContracts() throws Exception {
        Path specPath = Path.of("docs/openapi.json");
        assertThat(Files.isRegularFile(specPath)).isTrue();

        JsonNode root = JSON.readTree(Files.readString(specPath));
        assertThat(root.path("openapi").asString()).startsWith("3.1");
        assertThat(root.path("info").path("version").asString()).isEqualTo("2.0");

        JsonNode schemas = root.path("components").path("schemas");
        for (String schemaName : List.of(
                "PageResponseTripResponse",
                "PageResponseBookingHistoryResponse",
                "PageResponseBookingResponse")) {
            JsonNode schema = schemas.path(schemaName);
            assertThat(schema.isMissingNode()).isFalse();
            assertThat(schema.path("properties").has("items")).isTrue();
            assertThat(schema.path("properties").has("page")).isTrue();
            assertThat(schema.path("properties").has("size")).isTrue();
            assertThat(schema.path("properties").has("totalElements")).isTrue();
            assertThat(schema.path("properties").has("totalPages")).isTrue();
            assertThat(schema.path("properties").has("hasNext")).isTrue();
            assertThat(schema.path("properties").has("hasPrevious")).isTrue();
        }

        assertPaginatedEndpoint(root, "/api/trips", "#/components/schemas/PageResponseTripResponse");
        assertPaginatedEndpoint(root, "/api/users/me/bookings", "#/components/schemas/PageResponseBookingHistoryResponse");
        assertPaginatedEndpoint(root, "/api/admin/trips", "#/components/schemas/PageResponseTripResponse");
        assertPaginatedEndpoint(root, "/api/admin/bookings", "#/components/schemas/PageResponseBookingResponse");

        // GET /api/trips/{tripId} remains a non-paginated single TripResponse
        assertThat(root.path("paths").path("/api/trips/{tripId}").path("get")
                .path("responses").path("200").path("content").path("*/*").path("schema").path("$ref").asString())
                .isEqualTo("#/components/schemas/TripResponse");

        // POST /api/bookings declares Idempotency-Key, 201 + Idempotency-Replayed, 409, 429, 503
        JsonNode createBooking = root.path("paths").path("/api/bookings").path("post");
        Set<String> headerParams = new HashSet<>();
        for (JsonNode param : createBooking.path("parameters")) {
            if ("header".equals(param.path("in").asString())) {
                headerParams.add(param.path("name").asString());
            }
        }
        assertThat(headerParams).contains("Idempotency-Key");

        JsonNode responses = createBooking.path("responses");
        assertThat(responses.has("201")).isTrue();
        assertThat(responses.path("201").path("headers").has("Idempotency-Replayed")).isTrue();
        assertThat(responses.has("400")).isTrue();
        assertThat(responses.has("409")).isTrue();
        assertThat(responses.has("429")).isTrue();
        assertThat(responses.path("429").path("headers").has("Retry-After")).isTrue();
        assertThat(responses.has("503")).isTrue();
        assertThat(responses.path("503").path("headers").has("Retry-After")).isTrue();
    }

    private static void assertPaginatedEndpoint(JsonNode root, String path, String expectedSchemaRef) {
        JsonNode getOp = root.path("paths").path(path).path("get");
        Set<String> queryParams = new HashSet<>();
        for (JsonNode param : getOp.path("parameters")) {
            if ("query".equals(param.path("in").asString())) {
                queryParams.add(param.path("name").asString());
            }
        }
        assertThat(queryParams).contains("page", "size");
        assertThat(getOp.path("responses").path("200").path("content").path("*/*").path("schema").path("$ref").asString())
                .isEqualTo(expectedSchemaRef);
        assertThat(getOp.path("responses").has("400")).isTrue();
    }
}
