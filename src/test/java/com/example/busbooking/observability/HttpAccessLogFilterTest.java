package com.example.busbooking.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpAccessLogFilterTest {
    private Logger filterLogger;
    private Level previousLevel;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void attachAppender() {
        filterLogger = (Logger) LoggerFactory.getLogger(HttpAccessLogFilter.class);
        previousLevel = filterLogger.getLevel();
        filterLogger.setLevel(Level.DEBUG);
        appender = new ListAppender<>();
        appender.start();
        filterLogger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        filterLogger.detachAppender(appender);
        appender.stop();
        filterLogger.setLevel(previousLevel);
    }

    @Test
    void logsSafeRequestMetadataWithoutQueryStringOrHeaders() throws Exception {
        var filter = new HttpAccessLogFilter(true, 5000);
        var request = new MockHttpServletRequest("GET", "/api/trips");
        request.setQueryString("token=secret-query-val&email=hoang@example.com");
        request.addHeader("Authorization", "Bearer top-secret-jwt");
        request.setRemoteAddr("10.0.0.15");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> response.setStatus(200));

        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.getFirst();
        assertThat(event.getLevel()).isEqualTo(Level.INFO);
        assertThat(event.getFormattedMessage())
                .contains("http_request")
                .contains("method=GET")
                .contains("path=/api/trips")
                .contains("status=200")
                .contains("remoteAddr=10.0.0.15")
                .doesNotContain("secret-query-val", "hoang@example.com", "top-secret-jwt", "Bearer");
    }

    @Test
    void logsSlowRequestAsWarningEvenWhenAccessLogDisabled() throws Exception {
        var filter = new HttpAccessLogFilter(false, 1);
        var request = new MockHttpServletRequest("POST", "/api/bookings");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            response.setStatus(201);
        });

        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.getFirst();
        assertThat(event.getLevel()).isEqualTo(Level.WARN);
        assertThat(event.getFormattedMessage())
                .contains("http_request_slow")
                .contains("method=POST")
                .contains("path=/api/bookings")
                .contains("status=201")
                .contains("thresholdMs=1");
    }

    @Test
    void logsServerErrorAndExceptionAsErrorAndRethrows() throws Exception {
        var filter = new HttpAccessLogFilter(true, 5000);

        var err500Req = new MockHttpServletRequest("GET", "/api/trips/99");
        var err500Res = new MockHttpServletResponse();
        filter.doFilter(err500Req, err500Res, (req, res) -> err500Res.setStatus(503));

        var exReq = new MockHttpServletRequest("POST", "/api/bookings");
        var exRes = new MockHttpServletResponse();
        assertThatThrownBy(() -> filter.doFilter(exReq, exRes, (req, res) -> {
            throw new IllegalStateException("db down");
        })).isInstanceOf(IllegalStateException.class).hasMessage("db down");

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.ERROR);
        assertThat(appender.list.get(0).getFormattedMessage()).contains("status=503");
        assertThat(appender.list.get(1).getLevel()).isEqualTo(Level.ERROR);
        assertThat(appender.list.get(1).getFormattedMessage())
                .contains("status=500")
                .contains("outcome=exception")
                .contains("exceptionType=IllegalStateException");
    }

    @Test
    void logsSuccessfulHealthProbeAtDebugInsteadOfInfo() throws Exception {
        var filter = new HttpAccessLogFilter(true, 5000);
        var request = new MockHttpServletRequest("GET", "/actuator/health");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> response.setStatus(200));

        assertThat(appender.list).hasSize(1);
        assertThat(appender.list.getFirst().getLevel()).isEqualTo(Level.DEBUG);
    }
}
