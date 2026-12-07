package com.example.busbooking.business.port.resilience;

import java.util.function.Supplier;

public interface BulkheadExecutor {
    String BOOKING_WRITE = "bookingWrite";
    String TRIP_READ = "tripRead";
    String SMTP = "smtp";

    <T> T execute(String name, Supplier<T> action);

    static BulkheadExecutor noOp() {
        return NoOpBulkheadExecutor.INSTANCE;
    }

    final class NoOpBulkheadExecutor implements BulkheadExecutor {
        private static final NoOpBulkheadExecutor INSTANCE = new NoOpBulkheadExecutor();

        @Override
        public <T> T execute(String name, Supplier<T> action) {
            return action.get();
        }
    }
}
