package com.example.busbooking.observability;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestIdFilterTest {
    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void generatesUuidSetsHeaderAndMdcThenClearsMdc() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/trips");
        var response = new MockHttpServletResponse();
        var observedMdc = new AtomicReference<String>();

        filter.doFilter(request, response, (req, res) -> observedMdc.set(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)));

        String headerId = response.getHeader(RequestIdFilter.REQUEST_ID_HEADER);
        assertThat(headerId).isNotBlank();
        assertThat(UUID.fromString(headerId)).isNotNull();
        assertThat(observedMdc.get()).isEqualTo(headerId);
        assertThat(request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE)).isEqualTo(headerId);
        assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNull();
    }

    @Test
    void propagatesValidIncomingRequestIdHeader() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/trips");
        request.addHeader(RequestIdFilter.REQUEST_ID_HEADER, "client.req-123_ABC");
        var response = new MockHttpServletResponse();
        var observedMdc = new AtomicReference<String>();

        filter.doFilter(request, response, (req, res) -> observedMdc.set(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)));

        assertThat(response.getHeader(RequestIdFilter.REQUEST_ID_HEADER)).isEqualTo("client.req-123_ABC");
        assertThat(observedMdc.get()).isEqualTo("client.req-123_ABC");
        assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNull();
    }

    @Test
    void replacesUnsafeIncomingRequestIdHeadersToPreventLogInjection() throws Exception {
        for (String unsafe : new String[] {
                "abc\r\nInjected: true",
                "req with spaces",
                "\"quoted\"",
                "<script>alert(1)</script>",
                "a".repeat(65)}) {
            var request = new MockHttpServletRequest("GET", "/api/trips");
            request.addHeader(RequestIdFilter.REQUEST_ID_HEADER, unsafe);
            var response = new MockHttpServletResponse();

            filter.doFilter(request, response, (req, res) -> {
                String currentMdc = MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY);
                assertThat(currentMdc).isNotEqualTo(unsafe);
                assertThat(UUID.fromString(currentMdc)).isNotNull();
            });

            String headerId = response.getHeader(RequestIdFilter.REQUEST_ID_HEADER);
            assertThat(headerId).isNotEqualTo(unsafe);
            assertThat(UUID.fromString(headerId)).isNotNull();
        }
    }

    @Test
    void clearsMdcEvenWhenDownstreamThrowsException() {
        var request = new MockHttpServletRequest("POST", "/api/bookings");
        var response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNotBlank();
            throw new ServletException("boom");
        })).isInstanceOf(ServletException.class).hasMessage("boom");

        assertThat(response.getHeader(RequestIdFilter.REQUEST_ID_HEADER)).isNotBlank();
        assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNull();
    }

    @Test
    void reusesRequestIdAttributeAcrossErrorDispatch() throws Exception {
        var request = new MockHttpServletRequest("GET", "/error");
        request.setDispatcherType(DispatcherType.ERROR);
        request.setAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE, "original-req-99");
        var response = new MockHttpServletResponse();
        var observedMdc = new AtomicReference<String>();

        filter.doFilter(request, response, (req, res) -> observedMdc.set(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)));

        assertThat(observedMdc.get()).isEqualTo("original-req-99");
        assertThat(response.getHeader(RequestIdFilter.REQUEST_ID_HEADER)).isEqualTo("original-req-99");
        assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNull();
    }

    @Test
    void restoresPreExistingMdcValueOnExit() throws Exception {
        MDC.put(RequestIdFilter.REQUEST_ID_MDC_KEY, "outer-id");
        var request = new MockHttpServletRequest("GET", "/api/locations");
        request.addHeader(RequestIdFilter.REQUEST_ID_HEADER, "inner-id");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) ->
                assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isEqualTo("inner-id"));

        assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isEqualTo("outer-id");
    }
}
