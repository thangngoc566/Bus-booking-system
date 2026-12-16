package com.example.busbooking.cache;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lightweight circuit breaker protecting application threads from repeated
 * Redis socket timeouts during outages.
 */
public final class RedisFailureCircuit {

    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    private final int failureThreshold;
    private final long cooldownMillis;
    private final Clock clock;
    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong openedAtMillis = new AtomicLong(0L);
    private final AtomicInteger halfOpenInFlight = new AtomicInteger(0);

    public RedisFailureCircuit(int failureThreshold, Duration cooldown, Clock clock) {
        this.failureThreshold = Math.max(0, failureThreshold);
        this.cooldownMillis = cooldown == null ? 0L : Math.max(0L, cooldown.toMillis());
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public static RedisFailureCircuit disabled() {
        return new RedisFailureCircuit(0, Duration.ZERO, Clock.systemUTC());
    }

    public boolean isEnabled() {
        return failureThreshold > 0 && cooldownMillis > 0;
    }

    public boolean allowRequest() {
        if (!isEnabled()) {
            return true;
        }
        State current = state.get();
        if (current == State.CLOSED) {
            return true;
        }
        if (current == State.OPEN) {
            long elapsed = clock.millis() - openedAtMillis.get();
            if (elapsed < cooldownMillis) {
                return false;
            }
            if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                halfOpenInFlight.set(1);
                return true;
            }
            return false;
        }
        return halfOpenInFlight.compareAndSet(0, 1);
    }

    public void recordSuccess() {
        if (!isEnabled()) {
            return;
        }
        consecutiveFailures.set(0);
        halfOpenInFlight.set(0);
        state.set(State.CLOSED);
    }

    public void recordFailure() {
        if (!isEnabled()) {
            return;
        }
        if (state.get() == State.HALF_OPEN) {
            openedAtMillis.set(clock.millis());
            halfOpenInFlight.set(0);
            state.set(State.OPEN);
            return;
        }
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= failureThreshold) {
            openedAtMillis.set(clock.millis());
            state.set(State.OPEN);
        }
    }

    public State currentState() {
        return state.get();
    }

    public int consecutiveFailures() {
        return consecutiveFailures.get();
    }

    public void reset() {
        consecutiveFailures.set(0);
        halfOpenInFlight.set(0);
        openedAtMillis.set(0L);
        state.set(State.CLOSED);
    }
}