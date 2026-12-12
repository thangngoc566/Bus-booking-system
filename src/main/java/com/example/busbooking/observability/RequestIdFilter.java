package com.example.busbooking.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Assigns or propagates a sanitized {@code X-Request-ID} correlation token into SLF4J MDC
 * and the HTTP response header for every request and error dispatch.
 */
public final class RequestIdFilter extends OncePerRequestFilter {
    public static final String REQUEST_ID_HEADER = "X-Request-ID";
    public static final String REQUEST_ID_MDC_KEY = "requestId";
    public static final String REQUEST_ID_ATTRIBUTE = RequestIdFilter.class.getName() + ".REQUEST_ID";

    private static final Pattern VALID_REQUEST_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String requestId = resolveRequestId(request);
        request.setAttribute(REQUEST_ID_ATTRIBUTE, requestId);
        response.setHeader(REQUEST_ID_HEADER, requestId);

        String previousMdc = MDC.get(REQUEST_ID_MDC_KEY);
        MDC.put(REQUEST_ID_MDC_KEY, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            if (previousMdc != null) {
                MDC.put(REQUEST_ID_MDC_KEY, previousMdc);
            } else {
                MDC.remove(REQUEST_ID_MDC_KEY);
            }
        }
    }

    private static String resolveRequestId(HttpServletRequest request) {
        Object existingAttr = request.getAttribute(REQUEST_ID_ATTRIBUTE);
        if (existingAttr instanceof String attr && isValidRequestId(attr)) {
            return attr;
        }
        String incoming = request.getHeader(REQUEST_ID_HEADER);
        if (isValidRequestId(incoming)) {
            return incoming;
        }
        return UUID.randomUUID().toString();
    }

    private static boolean isValidRequestId(String candidate) {
        return candidate != null && VALID_REQUEST_ID.matcher(candidate).matches();
    }
}
