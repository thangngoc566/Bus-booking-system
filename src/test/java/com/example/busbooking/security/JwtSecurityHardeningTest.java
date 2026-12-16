package com.example.busbooking.security;

import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.enums.UserStatus;
import com.example.busbooking.domain.model.Role;
import com.example.busbooking.domain.model.User;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.example.busbooking.security.JwtTestSupport.CLOCK;
import static com.example.busbooking.security.JwtTestSupport.NOW;
import static com.example.busbooking.security.JwtTestSupport.key;
import static com.example.busbooking.security.JwtTestSupport.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class JwtSecurityHardeningTest {
    private final JwtService jwt = new JwtService(properties(), CLOCK);

    @BeforeEach
    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsAlgNoneUnsignedAndMixedCaseAlgorithmConfusionAttacks() {
        String payload = encodeBase64Url(
                "{\"sub\":\"42\",\"iss\":\"busbooking-test\",\"iat\":"
                        + NOW.getEpochSecond()
                        + ",\"exp\":"
                        + NOW.plusSeconds(3600).getEpochSecond()
                        + "}");
        for (String alg : List.of("none", "NONE", "NoNe")) {
            String header = encodeBase64Url("{\"alg\":\"" + alg + "\",\"typ\":\"JWT\"}");
            assertRejected(header + "." + payload + ".");
            assertRejected(header + "." + payload + ".fake-signature");
        }
    }

    @Test
    void rejectsSingleBitTamperingAcrossHeaderPayloadSignatureAndCrossUserSwap() {
        String tokenUser42 = jwt.issue(42L).value();
        String tokenUser1 = jwt.issue(1L).value();
        String[] parts42 = tokenUser42.split("\\.");
        String[] parts1 = tokenUser1.split("\\.");

        assertRejected(flipMiddleChar(parts42[0]) + "." + parts42[1] + "." + parts42[2]);
        assertRejected(parts42[0] + "." + flipMiddleChar(parts42[1]) + "." + parts42[2]);
        assertRejected(parts42[0] + "." + parts42[1] + "." + flipMiddleChar(parts42[2]));
        assertRejected(parts1[0] + "." + parts1[1] + "." + parts42[2]);
    }

    @Test
    void ignoresInjectedPrivilegeClaimsAndLoadsAuthoritativeRoleFromRepository() throws Exception {
        UserRepository users = mock(UserRepository.class);
        when(users.findById(42L)).thenReturn(Optional.of(activeUser(42L, RoleName.USER, true)));
        var filter = new JwtAuthenticationFilter(
                jwt,
                new CurrentUserLoader(users),
                (req, res, ex) -> res.setStatus(401));

        String forgedToken = Jwts.builder()
                .subject("42")
                .issuer("busbooking-test")
                .issuedAt(Date.from(NOW))
                .expiration(Date.from(NOW.plusSeconds(3600)))
                .claim("role", "SUPER_ADMIN")
                .claim("authorities", List.of("ROLE_SUPER_ADMIN"))
                .claim("admin", true)
                .signWith(key("HmacSHA256"), Jwts.SIG.HS256)
                .compact();

        var request = new MockHttpServletRequest("GET", "/api/users/me");
        request.addHeader("Authorization", "Bearer " + forgedToken);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            assertThat(auth).isNotNull();
            assertThat(auth.getPrincipal()).isEqualTo(new AuthenticatedPrincipal(42L, "user42@example.com", RoleName.USER));
            assertThat(auth.getAuthorities())
                    .extracting("authority")
                    .containsExactly("ROLE_USER")
                    .doesNotContain("ROLE_SUPER_ADMIN");
        });

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void rejectsStructuralAndHeaderInjectionAttacksInAuthorizationHeader() throws Exception {
        UserRepository users = mock(UserRepository.class);
        AtomicInteger deniedCount = new AtomicInteger();
        AuthenticationEntryPoint entryPoint = (req, res, ex) -> {
            deniedCount.incrementAndGet();
            res.setStatus(401);
        };
        var filter = new JwtAuthenticationFilter(jwt, new CurrentUserLoader(users), entryPoint);
        String validToken = jwt.issue(42L).value();

        List<String> maliciousHeaders = List.of(
                "Bearer a.b",
                "Bearer a.b.c.d",
                "Bearer " + validToken + " ",
                "Bearer " + validToken + " extra",
                " Bearer " + validToken,
                "Bearer\t" + validToken,
                "Bearer " + validToken + "\r\nX-Injected: true");

        for (String header : maliciousHeaders) {
            var request = new MockHttpServletRequest("GET", "/api/auth/me");
            request.addHeader("Authorization", header);
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> {
                throw new AssertionError("Downstream controller must never execute for malformed header");
            });
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }

        assertThat(deniedCount).hasValue(maliciousHeaders.size());
        verifyNoInteractions(users);
    }

    @Test
    void enforcesJwtSecretValidationRedactionAndKeySeparationFromOtpSecret() {
        var props = properties();
        assertThat(props.toString()).isEqualTo("JwtProperties[REDACTED]");
        assertThat(props.toString()).doesNotContain(JwtTestSupport.SECRET);

        var weakProps = properties();
        weakProps.setSecret(Base64.getEncoder().encodeToString(new byte[16]));
        assertThatThrownBy(weakProps::validatedSigningKey).isInstanceOf(IllegalStateException.class);

        var fractionalTtlProps = properties();
        fractionalTtlProps.setExpirationMs(1500);
        assertThatThrownBy(fractionalTtlProps::validatedSigningKey).isInstanceOf(IllegalStateException.class);

        var zeroTtlProps = properties();
        zeroTtlProps.setExpirationMs(0);
        assertThatThrownBy(zeroTtlProps::validatedSigningKey).isInstanceOf(IllegalStateException.class);

        var untrimmedIssuerProps = properties();
        untrimmedIssuerProps.setIssuer(" busbooking ");
        assertThatThrownBy(untrimmedIssuerProps::validatedSigningKey).isInstanceOf(IllegalStateException.class);

        byte[] otpBytes = "otp-only-32-byte-secret-key-2026".getBytes(StandardCharsets.UTF_8);
        String signedWithOtpKey = Jwts.builder()
                .subject("42")
                .issuer("busbooking-test")
                .issuedAt(Date.from(NOW))
                .expiration(Date.from(NOW.plusSeconds(3600)))
                .signWith(new SecretKeySpec(otpBytes, "HmacSHA256"), Jwts.SIG.HS256)
                .compact();
        assertRejected(signedWithOtpKey);
    }

    @Test
    void revokesAccessImmediatelyWhenUserBecomesInactiveOrUnverifiedMidSession() throws Exception {
        UserRepository users = mock(UserRepository.class);
        when(users.findById(42L))
                .thenReturn(Optional.of(activeUser(42L, RoleName.USER, true)))
                .thenReturn(Optional.of(new User(42L, "User 42", "user42@example.com", "hash", "0901234567",
                        new Role(1L, RoleName.USER), UserStatus.INACTIVE, true, null, null)))
                .thenReturn(Optional.of(activeUser(42L, RoleName.USER, false)));

        var filter = new JwtAuthenticationFilter(
                jwt,
                new CurrentUserLoader(users),
                (req, res, ex) -> res.setStatus(401));
        String token = jwt.issue(42L).value();

        // 1st call: ACTIVE & verified -> passes
        var okRequest = new MockHttpServletRequest("GET", "/api/users/me");
        okRequest.addHeader("Authorization", "Bearer " + token);
        var okResponse = new MockHttpServletResponse();
        filter.doFilter(okRequest, okResponse, (req, res) -> okResponse.setStatus(200));
        assertThat(okResponse.getStatus()).isEqualTo(200);

        // 2nd & 3rd calls: INACTIVE then emailVerified=false -> immediately 401
        for (int attempt = 0; attempt < 2; attempt++) {
            var blockedRequest = new MockHttpServletRequest("GET", "/api/users/me");
            blockedRequest.addHeader("Authorization", "Bearer " + token);
            var blockedResponse = new MockHttpServletResponse();
            filter.doFilter(blockedRequest, blockedResponse, (req, res) -> {
                throw new AssertionError("Revoked account must be blocked before controller");
            });
            assertThat(blockedResponse.getStatus()).isEqualTo(401);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
    }

    private void assertRejected(String token) {
        assertThatThrownBy(() -> jwt.verify(token))
                .isInstanceOf(JwtAuthenticationException.class)
                .hasMessage("Authentication is required")
                .hasNoCause();
    }

    private static String encodeBase64Url(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String flipMiddleChar(String segment) {
        int idx = segment.length() / 2;
        char current = segment.charAt(idx);
        char replacement = current == 'A' ? 'B' : 'A';
        return segment.substring(0, idx) + replacement + segment.substring(idx + 1);
    }

    private static User activeUser(Long id, RoleName role, boolean verified) {
        return new User(id, "User " + id, "user" + id + "@example.com", "hash", "0901234567",
                new Role(1L, role), UserStatus.ACTIVE, verified, null, null);
    }
}
