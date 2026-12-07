package com.example.busbooking.security.ratelimit;

public interface AuthRateLimiter {
    AuthRequestRateLimiter.Decision consume(String remoteAddress, String path);
}
