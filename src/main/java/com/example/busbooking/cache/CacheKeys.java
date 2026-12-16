package com.example.busbooking.cache;

import com.example.busbooking.domain.enums.OperatorStatus;
import com.example.busbooking.domain.enums.RouteStatus;
import com.example.busbooking.domain.enums.VehicleStatus;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;

final class CacheKeys {
    static final String LOCATIONS_VERSION = "busbooking:v:locations";
    static final String OPERATORS_VERSION = "busbooking:v:operators";
    static final String ROUTES_VERSION = "busbooking:v:routes";
    static final String VEHICLES_VERSION = "busbooking:v:vehicles";
    static final String TRIP_CATALOG_VERSION = "busbooking:v:trip-catalog";
    static final String TRIP_SEARCH_VERSION = "busbooking:v:trip-search";

    private CacheKeys() { }

    static String locationById(String version, Long id) {
        return "busbooking:loc:v" + version + ":id:" + id;
    }

    static String locationSearch(String version, String query) {
        return "busbooking:loc:v" + version + ":q:" + encodeQuery(query);
    }

    static String operatorSearch(String version, String query, OperatorStatus status) {
        return "busbooking:op:v" + version + ":q:" + encodeQuery(query) + ":st:" + formatEnum(status);
    }

    static String routeById(String version, Long id) {
        return "busbooking:route:v" + version + ":id:" + id;
    }

    static String routeSearch(String version, Long originId, Long destinationId, RouteStatus status) {
        return "busbooking:route:v" + version
                + ":o:" + (originId == null ? "*" : originId)
                + ":d:" + (destinationId == null ? "*" : destinationId)
                + ":st:" + formatEnum(status);
    }

    static String vehicleById(String version, Long id) {
        return "busbooking:veh:v" + version + ":id:" + id;
    }

    static String vehicleSearch(String version, String query, Long operatorId, VehicleStatus status) {
        return "busbooking:veh:v" + version
                + ":q:" + encodeQuery(query)
                + ":op:" + (operatorId == null ? "*" : operatorId)
                + ":st:" + formatEnum(status);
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

    private static String formatEnum(Enum<?> value) {
        return value == null ? "*" : value.name();
    }
}