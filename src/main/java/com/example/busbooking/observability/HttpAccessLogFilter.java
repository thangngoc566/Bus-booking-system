package com.example.busbooking.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Emits structured HTTP access and slow-request logs without logging query strings,
 * request bodies, or authorization headers.
 */
public final class HttpAccessLogFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(HttpAccessLogFilter.class);
    private static final Set<String> HEALTH_PROBE_PATHS = Set.of(
            "/actuator/health",
            "/actuator/health/liveness",
            "/actuator/health/readiness");

    private final boolean accessLogEnabled;
    private final long slowRequestThresholdMs;

    public HttpAccessLogFilter(boolean accessLogEnabled, long slowRequestThresholdMs) {
        this.accessLogEnabled = accessLogEnabled;
        this.slowRequestThresholdMs = Math.max(0L, slowRequestThresholdMs);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        long startNanos = System.nanoTime();
        String method = request.getMethod();
        String path = request.getRequestURI();
        String remoteAddr = request.getRemoteAddr();

        try {
            chain.doFilter(request, response);
        } catch (RuntimeException | ServletException | IOException ex) {
            long durationMs = elapsedMs(startNanos);
            log.error(
                    "http_request method={} path={} status=500 durationMs={} remoteAddr={} outcome=exception exceptionType={}",
                    method,
                    path,
                    durationMs,
                    remoteAddr,
                    ex.getClass().getSimpleName());
            throw ex;
        }

        long durationMs = elapsedMs(startNanos);
        int status = response.getStatus();

        if (status >= 500) {
            log.error(
                    "http_request method={} path={} status={} durationMs={} remoteAddr={}",
                    method,
                    path,
                    status,
                    durationMs,
                    remoteAddr);
        } else if (slowRequestThresholdMs > 0 && durationMs >= slowRequestThresholdMs) {
            log.warn(
                    "http_request_slow method={} path={} status={} durationMs={} thresholdMs={} remoteAddr={}",
                    method,
                    path,
                    status,
                    durationMs,
                    slowRequestThresholdMs,
                    remoteAddr);
        } else if (status < 400 && HEALTH_PROBE_PATHS.contains(path)) {
            log.debug(
                    "http_request method={} path={} status={} durationMs={} remoteAddr={}",
                    method,
                    path,
                    status,
                    durationMs,
                    remoteAddr);
        } else if (status >= 400 && accessLogEnabled) {
            log.warn(
                    "http_request method={} path={} status={} durationMs={} remoteAddr={}",
                    method,
                    path,
                    status,
                    durationMs,
                    remoteAddr);
        } else if (accessLogEnabled) {
            log.info(
                    "http_request method={} path={} status={} durationMs={} remoteAddr={}",
                    method,
                    path,
                    status,
                    durationMs,
                    remoteAddr);
        }
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
    }
}
