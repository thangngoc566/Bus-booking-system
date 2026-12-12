package com.example.busbooking.observability;

import com.example.busbooking.exception.ApiErrorWriter;
import com.example.busbooking.security.CurrentUserLoader;
import com.example.busbooking.security.JwtService;
import com.example.busbooking.security.JwtTestSupport;
import com.example.busbooking.security.SecurityConfig;
import com.example.busbooking.security.JwtAuthenticationFilter;
import com.example.busbooking.security.ratelimit.AuthRateLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = RequestCorrelationWebMvcTest.ProbeController.class)
@ActiveProfiles("test")
@ImportAutoConfiguration({
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class})
@Import({
        SecurityConfig.class,
        ApiErrorWriter.class,
        ObservabilityWebConfig.class,
        RequestCorrelationWebMvcTest.SecurityTestBeans.class,
        RequestCorrelationWebMvcTest.ProbeController.class})
class RequestCorrelationWebMvcTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private FilterChainProxy securityChain;

    @Autowired
    private ApplicationContext context;

    @MockitoBean
    private CurrentUserLoader currentUserLoader;

    @Test
    void assignsGeneratedUuidWhenRequestIdHeaderIsMissing() throws Exception {
        var result = mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists(RequestIdFilter.REQUEST_ID_HEADER))
                .andReturn();

        String requestId = result.getResponse().getHeader(RequestIdFilter.REQUEST_ID_HEADER);
        assertThat(UUID.fromString(requestId)).isNotNull();
    }

    @Test
    void echoesValidIncomingRequestIdHeader() throws Exception {
        mvc.perform(get("/actuator/health").header(RequestIdFilter.REQUEST_ID_HEADER, "client-req-01"))
                .andExpect(status().isOk())
                .andExpect(header().string(RequestIdFilter.REQUEST_ID_HEADER, "client-req-01"));
    }

    @Test
    void replacesUnsafeIncomingRequestIdHeader() throws Exception {
        String unsafe = "bad header value";
        var result = mvc.perform(get("/actuator/health").header(RequestIdFilter.REQUEST_ID_HEADER, unsafe))
                .andExpect(status().isOk())
                .andExpect(header().exists(RequestIdFilter.REQUEST_ID_HEADER))
                .andReturn();

        String assigned = result.getResponse().getHeader(RequestIdFilter.REQUEST_ID_HEADER);
        assertThat(assigned).isNotEqualTo(unsafe);
        assertThat(UUID.fromString(assigned)).isNotNull();
    }

    @Test
    void attachesRequestIdEvenWhenSecurityRejectsEarlyWith401() throws Exception {
        mvc.perform(get("/actuator/metrics").header(RequestIdFilter.REQUEST_ID_HEADER, "early-401-id"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(RequestIdFilter.REQUEST_ID_HEADER, "early-401-id"))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    @Test
    void servletObservabilityFiltersDoNotDuplicateSecurityChainFilters() {
        var securityFilters = securityChain.getFilterChains().getFirst().getFilters();
        assertThat(securityFilters.stream().filter(JwtAuthenticationFilter.class::isInstance).count()).isEqualTo(1);
        assertThat(securityFilters.stream().filter(AuthRateLimitFilter.class::isInstance).count()).isEqualTo(1);
        assertThat(securityFilters.stream().filter(RequestIdFilter.class::isInstance).count()).isZero();
        assertThat(securityFilters.stream().filter(HttpAccessLogFilter.class::isInstance).count()).isZero();
        assertThat(context.getBeansOfType(RequestIdFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(HttpAccessLogFilter.class)).isEmpty();
    }

    @TestConfiguration
    static class SecurityTestBeans {
        @Bean
        Clock clock() {
            return JwtTestSupport.CLOCK;
        }

        @Bean
        JwtService jwtService(Clock clock) {
            return new JwtService(JwtTestSupport.properties(), clock);
        }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/actuator/health")
        Map<String, String> health() {
            return Map.of("status", "UP");
        }

        @GetMapping("/actuator/metrics")
        Map<String, String> metrics() {
            return Map.of("status", "OK");
        }
    }
}
