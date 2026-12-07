package com.example.busbooking.config;

import com.example.busbooking.business.port.resilience.BulkheadExecutor;
import com.example.busbooking.domain.exception.ServiceBusyException;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;

import java.util.function.Supplier;

public class ResilienceBulkheadExecutor implements BulkheadExecutor {
    private static final long DEFAULT_RETRY_AFTER_SECONDS = 2L;
    private final BulkheadRegistry registry;

    public ResilienceBulkheadExecutor(BulkheadRegistry registry) {
        this.registry = registry;
    }

    @Override
    public <T> T execute(String name, Supplier<T> action) {
        Bulkhead bulkhead = registry.bulkhead(name);
        try {
            return Bulkhead.decorateSupplier(bulkhead, action).get();
        } catch (BulkheadFullException ex) {
            throw new ServiceBusyException("Service is temporarily busy; please retry later", DEFAULT_RETRY_AFTER_SECONDS);
        }
    }
}
