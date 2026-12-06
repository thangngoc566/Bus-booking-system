package com.example.busbooking.phase2;

import com.example.busbooking.config.SensitiveDataMaskingConverter;
import com.example.busbooking.security.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CorrelationIdAndMaskingTest {

    @Test
    void correlationIdFilter_propagatesValidHeaderOrGeneratesUuidAndClearsMdc() throws Exception {
        CorrelationIdFilter filter = new CorrelationIdFilter();

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/trips");
        req.addHeader(CorrelationIdFilter.HEADER_NAME, "req-trace_12345");
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicReference<String> seenInChain = new AtomicReference<>();

        FilterChain chain = (request, response) -> seenInChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));
        filter.doFilter(req, res, chain);

        assertEquals("req-trace_12345", seenInChain.get());
        assertEquals("req-trace_12345", res.getHeader(CorrelationIdFilter.HEADER_NAME));
        assertNull(MDC.get(CorrelationIdFilter.MDC_KEY));

        // Unsafe CRLF header must be rejected and replaced with a generated UUID
        MockHttpServletRequest badReq = new MockHttpServletRequest("GET", "/api/trips");
        badReq.addHeader(CorrelationIdFilter.HEADER_NAME, "bad\r\ninject");
        MockHttpServletResponse badRes = new MockHttpServletResponse();
        assertThrows(IllegalStateException.class, () ->
                filter.doFilter(badReq, badRes, (r, w) -> {
                    throw new IllegalStateException("boom");
                }));
        String generated = badRes.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertNotNull(generated);
        assertNotEquals("bad\r\ninject", generated);
        assertNull(MDC.get(CorrelationIdFilter.MDC_KEY), "MDC must always be cleared even on exceptions");
    }

    @Test
    void sensitiveDataMaskingConverter_masksTokensPasswordsAndOtps() {
        String sample = "Auth fail Authorization=Bearer eyJhbGciOiJIUzI1NiJ9.abcdefghij.klmnop "
                + "payload={\"password\":\"MySecret1!\",\"otp\":\"654321\",\"email\":\"u@test.local\"} "
                + "secret=top_secret_val token=tok12345";
        String masked = SensitiveDataMaskingConverter.mask(sample);

        assertFalse(masked.contains("MySecret1!"));
        assertFalse(masked.contains("654321"));
        assertFalse(masked.contains("top_secret_val"));
        assertFalse(masked.contains("tok12345"));
        assertFalse(masked.contains("klmnop"));
        assertTrue(masked.contains("\"password\":\"***\""));
        assertTrue(masked.contains("\"otp\":\"***\""));
        assertTrue(masked.contains("secret=***"));
        assertTrue(masked.contains("u@test.local"));

        String escaped = SensitiveDataMaskingConverter.jsonEscape("line1\n\"quoted\"\\slash");
        assertEquals("line1\\n\\\"quoted\\\"\\\\slash", escaped);
    }
}
