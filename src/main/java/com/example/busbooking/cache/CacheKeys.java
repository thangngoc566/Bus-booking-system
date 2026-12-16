package com.example.busbooking.cache;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;

final class CacheKeys {
    static final String LOCATIONS_VERSION = "busbooking:v:locations";
    static final String TRIP_CATALOG_VERSION = "busbooking:v:trip-catalog";
    static final String TRIP_SEARCH_VERSION = "busbooking:v:trip-search";

    private CacheKeys() { }

    static String locationById(String version, Long id) {
        return "busbooking:loc:v" + version + ":id:" + id;
    }

    static String locationSearch(String version, String query) {
        String encoded = encodeQuery(query);
        return "busbooking:loc:v" + version + ":q:" + encoded;
    }

    static String tripDetail(String catalogVersion, Long tripId) {
        return "busbooking:trip:detail:v" + catalogVersion + ":" + tripId;
    }

    static String tripSearch(String catalogVersion, String searchVersion,
                             Long originId, Long destinationId, LocalDate departureDate) {
        return "busbooking:trip:search:v" + catalogVersion + ":s" + searchVersion
                + ":" + (originId == null ? "*" : originId)
                + ":" + (destinationId == null ? "*" : destinationId)
                + ":" + (departureDate == null ? "*" : departureDate);
    }

    static String tripSearch(String catalogVersion, String searchVersion,
                             Long originId, Long destinationId, LocalDate departureDate,
                             int page, int size) {
        return tripSearch(catalogVersion, searchVersion, originId, destinationId, departureDate)
                + ":p" + page + ":sz" + size;
    }

    static String authUser(Long userId) {
        return "busbooking:auth:user:" + userId;
    }

    private static String encodeQuery(String query) {
        if (query == null || query.isEmpty()) {
            return "_all_";
        }
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(query.getBytes(StandardCharsets.UTF_8));
    }
}