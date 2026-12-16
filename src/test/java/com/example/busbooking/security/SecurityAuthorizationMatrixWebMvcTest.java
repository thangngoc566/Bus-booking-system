package com.example.busbooking.security;

import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.exception.ApiErrorWriter;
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
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = SecurityAuthorizationMatrixWebMvcTest.MatrixStubController.class)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "auth.cors.allowed-origins=https://client.example",
        "springdoc.api-docs.enabled=false"
})
@ImportAutoConfiguration({
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class})
@Import({
        SecurityConfig.class,
        ApiErrorWriter.class,
        SecurityAuthorizationMatrixWebMvcTest.TestBeans.class,
        SecurityAuthorizationMatrixWebMvcTest.MatrixStubController.class})
class SecurityAuthorizationMatrixWebMvcTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private CurrentUserLoader currentUserLoader;

    private String userToken;
    private String adminToken;
    private String superAdminToken;

    @BeforeEach
    void setupPrincipals() {
        when(currentUserLoader.loadById(1L))
                .thenReturn(new AuthenticatedPrincipal(1L, "user@example.com", RoleName.USER));
        when(currentUserLoader.loadById(2L))
                .thenReturn(new AuthenticatedPrincipal(2L, "admin@example.com", RoleName.ADMIN));
        when(currentUserLoader.loadById(3L))
                .thenReturn(new AuthenticatedPrincipal(3L, "super@example.com", RoleName.SUPER_ADMIN));

        userToken = jwtService.issue(1L).value();
        adminToken = jwtService.issue(2L).value();
        superAdminToken = jwtService.issue(3L).value();
    }

    @Test
    void publicGetRoutesAllowAnonymousAndAllAuthenticatedRoles() throws Exception {
        for (String path : List.of(
                "/api/trips",
                "/api/trips/1",
                "/api/locations",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/health/readiness")) {
            mvc.perform(get(path)).andExpect(status().isOk());
            for (String token : List.of(userToken, adminToken, superAdminToken)) {
                mvc.perform(withBearer(get(path), token)).andExpect(status().isOk());
            }
        }
    }

    @Test
    void sharedAuthenticatedRoutesRequireLoginAndAllowAnyRole() throws Exception {
        for (MockHttpServletRequestBuilder request : List.of(
                get("/api/auth/me"),
                get("/api/users/me"),
                put("/api/users/me"),
                get("/api/bookings/10"),
                delete("/api/bookings/10"))) {
            expectUnauthorized(request);
        }

        for (String token : List.of(userToken, adminToken, superAdminToken)) {
            mvc.perform(withBearer(get("/api/auth/me"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/api/users/me"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(put("/api/users/me"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/api/bookings/10"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(delete("/api/bookings/10"), token)).andExpect(status().isOk());
        }
    }

    @Test
    void userOnlyRoutesRejectAnonymousAndForbidAdminOrSuperAdmin() throws Exception {
        expectUnauthorized(get("/api/users/me/bookings"));
        expectUnauthorized(post("/api/bookings"));

        mvc.perform(withBearer(get("/api/users/me/bookings"), userToken)).andExpect(status().isOk());
        mvc.perform(withBearer(post("/api/bookings"), userToken)).andExpect(status().isOk());

        for (String privilegedToken : List.of(adminToken, superAdminToken)) {
            expectForbidden(withBearer(get("/api/users/me/bookings"), privilegedToken));
            expectForbidden(withBearer(post("/api/bookings"), privilegedToken));
        }
    }

    @Test
    void adminAndActuatorOperationalRoutesAllowAdminAndSuperAdminOnly() throws Exception {
        for (MockHttpServletRequestBuilder anonRequest : List.of(
                get("/api/admin/trips"),
                post("/api/admin/trips"),
                get("/api/admin/bookings"),
                get("/api/admin/locations"),
                get("/actuator/metrics"),
                get("/actuator/prometheus"),
                get("/actuator/info"))) {
            expectUnauthorized(anonRequest);
        }

        for (MockHttpServletRequestBuilder userRequest : List.of(
                get("/api/admin/trips"),
                post("/api/admin/trips"),
                get("/api/admin/bookings"),
                get("/api/admin/locations"),
                get("/actuator/metrics"),
                get("/actuator/prometheus"),
                get("/actuator/info"))) {
            expectForbidden(withBearer(userRequest, userToken));
        }

        for (String token : List.of(adminToken, superAdminToken)) {
            mvc.perform(withBearer(get("/api/admin/trips"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(post("/api/admin/trips"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/api/admin/bookings"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/api/admin/locations"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/actuator/metrics"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/actuator/prometheus"), token)).andExpect(status().isOk());
            mvc.perform(withBearer(get("/actuator/info"), token)).andExpect(status().isOk());
        }
    }

    @Test
    void superAdminRoleChangeRouteForbidsUserAndAdmin() throws Exception {
        expectUnauthorized(put("/api/admin/users/42/role"));
        expectForbidden(withBearer(put("/api/admin/users/42/role"), userToken));
        expectForbidden(withBearer(put("/api/admin/users/42/role"), adminToken));
        mvc.perform(withBearer(put("/api/admin/users/42/role"), superAdminToken)).andExpect(status().isOk());
    }

    @Test
    void defaultDenyBlocksUnlistedRoutesAndDisallowedMethodsEvenForPrivilegedUsers() throws Exception {
        expectUnauthorized(get("/api/internal/secret"));
        expectUnauthorized(post("/api/trips"));
        expectUnauthorized(get("/actuator/heapdump"));

        expectForbidden(withBearer(get("/actuator/heapdump"), userToken));
        for (String token : List.of(userToken, adminToken, superAdminToken)) {
            expectForbidden(withBearer(get("/api/internal/secret"), token));
            expectForbidden(withBearer(post("/api/trips"), token));
        }
    }

    @Test
    void corsAllowsIdempotencyAndCorrelationHeadersForAllowlistedOriginAndBlocksUnknownOrigin() throws Exception {
        mvc.perform(options("/api/bookings")
                        .header(HttpHeaders.ORIGIN, "https://client.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS,
                                "authorization,content-type,idempotency-key,x-request-id"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://client.example"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsStringIgnoringCase("Idempotency-Key")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsStringIgnoringCase("X-Request-ID")));

        mvc.perform(get("/api/trips").header(HttpHeaders.ORIGIN, "https://client.example"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://client.example"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsStringIgnoringCase("Idempotency-Replayed")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsStringIgnoringCase("Retry-After")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsStringIgnoringCase("X-Request-ID")));

        mvc.perform(options("/api/bookings")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    private MockHttpServletRequestBuilder withBearer(MockHttpServletRequestBuilder builder, String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private void expectUnauthorized(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    private void expectForbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @TestConfiguration
    static class TestBeans {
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
    static class MatrixStubController {
        @GetMapping({
                "/api/trips",
                "/api/trips/1",
                "/api/locations",
                "/api/auth/me",
                "/api/users/me",
                "/api/users/me/bookings",
                "/api/bookings/10",
                "/api/admin/trips",
                "/api/admin/bookings",
                "/api/admin/locations",
                "/api/internal/secret",
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/health/readiness",
                "/actuator/metrics",
                "/actuator/prometheus",
                "/actuator/info",
                "/actuator/heapdump"
        })
        Map<String, String> okGet() {
            return Map.of("status", "OK");
        }

        @PostMapping({"/api/trips", "/api/bookings", "/api/admin/trips"})
        Map<String, String> okPost() {
            return Map.of("status", "CREATED");
        }

        @PutMapping({"/api/users/me", "/api/admin/users/42/role"})
        Map<String, String> okPut() {
            return Map.of("status", "UPDATED");
        }

        @DeleteMapping("/api/bookings/10")
        Map<String, String> okDelete() {
            return Map.of("status", "DELETED");
        }
    }
}
