package com.example.busbooking.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.redis")
public class CacheProperties {
    private boolean enabled = true;
    private Cache cache = new Cache();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Cache getCache() { return cache; }
    public void setCache(Cache cache) { this.cache = cache; }

    public static class Cache {
        private long locationsTtlSeconds = 600;
        private long operatorsTtlSeconds = 600;
        private long routesTtlSeconds = 600;
        private long vehiclesTtlSeconds = 300;
        private long tripDetailTtlSeconds = 60;
        private long tripSearchTtlSeconds = 30;
        private long authUserTtlSeconds = 180;
        private long ttlJitterSeconds = 5;
        private int circuitFailureThreshold = 5;
        private long circuitCooldownSeconds = 15;

        public long getLocationsTtlSeconds() { return locationsTtlSeconds; }
        public void setLocationsTtlSeconds(long value) { this.locationsTtlSeconds = value; }
        public long getOperatorsTtlSeconds() { return operatorsTtlSeconds; }
        public void setOperatorsTtlSeconds(long value) { this.operatorsTtlSeconds = value; }
        public long getRoutesTtlSeconds() { return routesTtlSeconds; }
        public void setRoutesTtlSeconds(long value) { this.routesTtlSeconds = value; }
        public long getVehiclesTtlSeconds() { return vehiclesTtlSeconds; }
        public void setVehiclesTtlSeconds(long value) { this.vehiclesTtlSeconds = value; }
        public long getTripDetailTtlSeconds() { return tripDetailTtlSeconds; }
        public void setTripDetailTtlSeconds(long value) { this.tripDetailTtlSeconds = value; }
        public long getTripSearchTtlSeconds() { return tripSearchTtlSeconds; }
        public void setTripSearchTtlSeconds(long value) { this.tripSearchTtlSeconds = value; }
        public long getAuthUserTtlSeconds() { return authUserTtlSeconds; }
        public void setAuthUserTtlSeconds(long value) { this.authUserTtlSeconds = value; }
        public long getTtlJitterSeconds() { return ttlJitterSeconds; }
        public void setTtlJitterSeconds(long value) { this.ttlJitterSeconds = value; }
        public int getCircuitFailureThreshold() { return circuitFailureThreshold; }
        public void setCircuitFailureThreshold(int value) { this.circuitFailureThreshold = value; }
        public long getCircuitCooldownSeconds() { return circuitCooldownSeconds; }
        public void setCircuitCooldownSeconds(long value) { this.circuitCooldownSeconds = value; }
    }
}