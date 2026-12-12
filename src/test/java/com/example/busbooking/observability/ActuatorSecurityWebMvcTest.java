package com.example.busbooking.observability;

import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.exception.ApiErrorWriter;
import com.example.busbooking.security.AuthenticatedPrincipal;
import com.example.busbooking.security.CurrentUserLoader;
import com.example.busbooking.security.JwtService;
import com.example.busbooking.security.JwtTestSupport;
import com.example.busbooking.security.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ActuatorSecurityWebMvcTest.ActuatorStubController.class)
@ActiveProfiles("test")
@ImportAutoConfiguration({
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class})
@Import({
        SecurityConfig.class,
        ApiErrorWriter.class,
        ActuatorSecurityWebMvcTest.SecurityTestBeans.class,
        ActuatorSecurityWebMvcTest.ActuatorStubController.class})
class ActuatorSecurityWebMvcTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private CurrentUserLoader currentUserLoader;

    @BeforeEach
    void setupUsers() {
        when(currentUserLoader.loadById(1L))
                .thenReturn(new AuthenticatedPrincipal(1L, "user@example.com", RoleName.USER));
        when(currentUserLoader.loadById(2L))
                .thenReturn(new AuthenticatedPrincipal(2L, "admin@example.com", RoleName.ADMIN));
        when(currentUserLoader.loadById(3L))
                .thenReturn(new AuthenticatedPrincipal(3L, "super@example.com", RoleName.SUPER_ADMIN));
    }

    @Test
    void publicHealthAndProbeEndpointsAllowAnonymousGet() throws Exception {
        for (String path : List.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"));
        }
    }

    @Test
    void nonGetRequestToHealthIsProtected() throws Exception {
        String userToken = jwtService.issue(1L).value();

        mvc.perform(post("/actuator/health"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mvc.perform(post("/actuator/health").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    void adminActuatorEndpointsRequireAdminOrSuperAdminRole() throws Exception {
        String userToken = jwtService.issue(1L).value();
        String adminToken = jwtService.issue(2L).value();
        String superAdminToken = jwtService.issue(3L).value();

        for (String path : List.of(
                "/actuator/metrics",
                "/actuator/prometheus",
                "/actuator/info",
                "/actuator/health/db",
                "/actuator/env")) {
            mvc.perform(get(path))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

            mvc.perform(get(path).header("Authorization", "Bearer " + userToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));

            mvc.perform(get(path).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());

            mvc.perform(get(path).header("Authorization", "Bearer " + superAdminToken))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void invalidBearerTokenOnHealthReturnsJson401() throws Exception {
        mvc.perform(get("/actuator/health").header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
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
    static class ActuatorStubController {
        @GetMapping({"/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"})
        Map<String, String> health() {
            return Map.of("status", "UP");
        }

        @PostMapping("/actuator/health")
        Map<String, String> healthPost() {
            return Map.of("status", "UP");
        }

        @GetMapping({"/actuator/health/db", "/actuator/metrics", "/actuator/prometheus", "/actuator/info", "/actuator/env"})
        Map<String, String> protectedActuator() {
            return Map.of("status", "OK");
        }
    }
}
