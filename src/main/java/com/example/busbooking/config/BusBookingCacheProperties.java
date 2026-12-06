package com.example.busbooking.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "busbooking.cache")
public class BusBookingCacheProperties {
    private boolean enabled = false;
    private long locationsTtlSeconds = 600;
    private long tripsSearchTtlSeconds = 20;
    private long tripDetailTtlSeconds = 30;
    private long userIdentityTtlSeconds = 60;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getLocationsTtlSeconds() { return locationsTtlSeconds; }
    public void setLocationsTtlSeconds(long locationsTtlSeconds) { this.locationsTtlSeconds = locationsTtlSeconds; }
    public long getTripsSearchTtlSeconds() { return tripsSearchTtlSeconds; }
    public void setTripsSearchTtlSeconds(long tripsSearchTtlSeconds) { this.tripsSearchTtlSeconds = tripsSearchTtlSeconds; }
    public long getTripDetailTtlSeconds() { return tripDetailTtlSeconds; }
    public void setTripDetailTtlSeconds(long tripDetailTtlSeconds) { this.tripDetailTtlSeconds = tripDetailTtlSeconds; }
    public long getUserIdentityTtlSeconds() { return userIdentityTtlSeconds; }
    public void setUserIdentityTtlSeconds(long userIdentityTtlSeconds) { this.userIdentityTtlSeconds = userIdentityTtlSeconds; }
}
