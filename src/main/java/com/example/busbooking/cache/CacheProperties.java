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
        private long tripDetailTtlSeconds = 60;
        private long tripSearchTtlSeconds = 30;
        private long authUserTtlSeconds = 180;
        private long ttlJitterSeconds = 5;

        public long getLocationsTtlSeconds() { return locationsTtlSeconds; }
        public void setLocationsTtlSeconds(long value) { this.locationsTtlSeconds = value; }
        public long getTripDetailTtlSeconds() { return tripDetailTtlSeconds; }
        public void setTripDetailTtlSeconds(long value) { this.tripDetailTtlSeconds = value; }
        public long getTripSearchTtlSeconds() { return tripSearchTtlSeconds; }
        public void setTripSearchTtlSeconds(long value) { this.tripSearchTtlSeconds = value; }
        public long getAuthUserTtlSeconds() { return authUserTtlSeconds; }
        public void setAuthUserTtlSeconds(long value) { this.authUserTtlSeconds = value; }
        public long getTtlJitterSeconds() { return ttlJitterSeconds; }
        public void setTtlJitterSeconds(long value) { this.ttlJitterSeconds = value; }
    }
}