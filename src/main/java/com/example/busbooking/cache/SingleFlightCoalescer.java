package com.example.busbooking.cache;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Coalesces concurrent cache-miss loads for the same key within the JVM so only
 * one leader thread queries PostgreSQL while concurrent waiters share the result.
 */
public final class SingleFlightCoalescer {

    private final ConcurrentHashMap<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();
    private final LongAdder leaderExecutions = new LongAdder();
    private final LongAdder coalescedWaiters = new LongAdder();

    @SuppressWarnings("unchecked")
    public <T> T execute(String key, Supplier<T> loader) {
        Objects.requireNonNull(loader, "loader must not be null");
        if (key == null || key.isBlank()) {
            return loader.get();
        }
        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = inFlight.putIfAbsent(key, created);
        if (existing != null) {
            coalescedWaiters.increment();
            return (T) await(existing);
        }
        leaderExecutions.increment();
        try {
            T value = loader.get();
            created.complete(value);
            return value;
        } catch (Throwable ex) {
            created.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlight.remove(key, created);
        }
    }

    public int inFlightCount() {
        return inFlight.size();
    }

    public long leaderExecutions() {
        return leaderExecutions.sum();
    }

    public long coalescedWaiters() {
        return coalescedWaiters.sum();
    }

    private static Object await(CompletableFuture<Object> future) {
        try {
            return future.join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw ex;
        }
    }
}