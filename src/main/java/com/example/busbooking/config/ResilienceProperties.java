package com.example.busbooking.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "busbooking.resilience")
public class ResilienceProperties {
    private boolean enabled = true;
    private BulkheadSpec bookingWrite = new BulkheadSpec(64, 50);
    private BulkheadSpec tripRead = new BulkheadSpec(256, 25);
    private BulkheadSpec smtp = new BulkheadSpec(16, 200);
    private RetrySpec smtpRetry = new RetrySpec();
    private CircuitBreakerSpec smtpCircuitBreaker = new CircuitBreakerSpec();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public BulkheadSpec getBookingWrite() { return bookingWrite; }
    public void setBookingWrite(BulkheadSpec bookingWrite) { this.bookingWrite = bookingWrite; }
    public BulkheadSpec getTripRead() { return tripRead; }
    public void setTripRead(BulkheadSpec tripRead) { this.tripRead = tripRead; }
    public BulkheadSpec getSmtp() { return smtp; }
    public void setSmtp(BulkheadSpec smtp) { this.smtp = smtp; }
    public RetrySpec getSmtpRetry() { return smtpRetry; }
    public void setSmtpRetry(RetrySpec smtpRetry) { this.smtpRetry = smtpRetry; }
    public CircuitBreakerSpec getSmtpCircuitBreaker() { return smtpCircuitBreaker; }
    public void setSmtpCircuitBreaker(CircuitBreakerSpec smtpCircuitBreaker) { this.smtpCircuitBreaker = smtpCircuitBreaker; }

    public static class BulkheadSpec {
        private int maxConcurrentCalls;
        private long maxWaitDurationMs;

        public BulkheadSpec() {
        }

        public BulkheadSpec(int maxConcurrentCalls, long maxWaitDurationMs) {
            this.maxConcurrentCalls = maxConcurrentCalls;
            this.maxWaitDurationMs = maxWaitDurationMs;
        }

        public int getMaxConcurrentCalls() { return maxConcurrentCalls; }
        public void setMaxConcurrentCalls(int maxConcurrentCalls) { this.maxConcurrentCalls = maxConcurrentCalls; }
        public long getMaxWaitDurationMs() { return maxWaitDurationMs; }
        public void setMaxWaitDurationMs(long maxWaitDurationMs) { this.maxWaitDurationMs = maxWaitDurationMs; }
    }

    public static class RetrySpec {
        private int maxAttempts = 3;
        private long waitDurationMs = 200;
        private double multiplier = 2.0;

        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
        public long getWaitDurationMs() { return waitDurationMs; }
        public void setWaitDurationMs(long waitDurationMs) { this.waitDurationMs = waitDurationMs; }
        public double getMultiplier() { return multiplier; }
        public void setMultiplier(double multiplier) { this.multiplier = multiplier; }
    }

    public static class CircuitBreakerSpec {
        private float failureRateThreshold = 50.0f;
        private int minimumNumberOfCalls = 5;
        private int slidingWindowSize = 10;
        private long waitDurationInOpenStateSeconds = 15;
        private int permittedNumberOfCallsInHalfOpenState = 3;
        private long slowCallDurationThresholdMs = 3000;
        private float slowCallRateThreshold = 80.0f;

        public float getFailureRateThreshold() { return failureRateThreshold; }
        public void setFailureRateThreshold(float failureRateThreshold) { this.failureRateThreshold = failureRateThreshold; }
        public int getMinimumNumberOfCalls() { return minimumNumberOfCalls; }
        public void setMinimumNumberOfCalls(int minimumNumberOfCalls) { this.minimumNumberOfCalls = minimumNumberOfCalls; }
        public int getSlidingWindowSize() { return slidingWindowSize; }
        public void setSlidingWindowSize(int slidingWindowSize) { this.slidingWindowSize = slidingWindowSize; }
        public long getWaitDurationInOpenStateSeconds() { return waitDurationInOpenStateSeconds; }
        public void setWaitDurationInOpenStateSeconds(long waitDurationInOpenStateSeconds) { this.waitDurationInOpenStateSeconds = waitDurationInOpenStateSeconds; }
        public int getPermittedNumberOfCallsInHalfOpenState() { return permittedNumberOfCallsInHalfOpenState; }
        public void setPermittedNumberOfCallsInHalfOpenState(int permittedNumberOfCallsInHalfOpenState) { this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState; }
        public long getSlowCallDurationThresholdMs() { return slowCallDurationThresholdMs; }
        public void setSlowCallDurationThresholdMs(long slowCallDurationThresholdMs) { this.slowCallDurationThresholdMs = slowCallDurationThresholdMs; }
        public float getSlowCallRateThreshold() { return slowCallRateThreshold; }
        public void setSlowCallRateThreshold(float slowCallRateThreshold) { this.slowCallRateThreshold = slowCallRateThreshold; }
    }
}
