package com.example.busbooking.observability;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SensitiveDataMaskerTest {

    @Test
    void masksPasswordsAndSecretsInJsonAndKeyValueLogs() {
        String raw = "payload={\"password\":\"Secret123\",\"passwordHash\":\"$2a$10$abcdef123456\"} "
                + "password=Secret123 jwtSecret=abc123 email_otp_secret:mykey";

        String masked = SensitiveDataMasker.mask(raw);

        assertThat(masked).contains("\"password\":\"[REDACTED]\"");
        assertThat(masked).contains("\"passwordHash\":\"[REDACTED]\"");
        assertThat(masked).contains("password=[REDACTED]");
        assertThat(masked).contains("jwtSecret=[REDACTED]");
        assertThat(masked).contains("email_otp_secret:[REDACTED]");
        assertThat(masked).doesNotContain("Secret123", "$2a$10$abcdef123456", "abc123", "mykey");
    }

    @Test
    void masksJwtBearerTokensRawJwtsAndTokenFields() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.signature12345";
        String raw = "Authorization: Bearer " + jwt
                + " tokenType=Bearer rawJwt=" + jwt
                + " json={\"token\":\"" + jwt + "\"} GET /api/auth/me?token=secret123";

        String masked = SensitiveDataMasker.mask(raw);

        assertThat(masked).contains("Authorization: Bearer [REDACTED]");
        assertThat(masked).contains("tokenType=Bearer");
        assertThat(masked).contains("\"token\":\"[REDACTED]\"");
        assertThat(masked).contains("token=[REDACTED]");
        assertThat(masked).doesNotContain(jwt, "signature12345", "secret123");
    }

    @Test
    void masksOtpAndVerificationCodesWithoutManglingRegularNumbers() {
        String raw = "{\"otp\":\"482910\",\"code\":654321} otp=482910 verificationCode=123456 "
                + "verification code 998877 status=401 durationMs=1234 bookingCode=BK123456";

        String masked = SensitiveDataMasker.mask(raw);

        assertThat(masked).contains("\"otp\":\"[REDACTED]\"");
        assertThat(masked).contains("\"code\":\"[REDACTED]\"");
        assertThat(masked).contains("otp=[REDACTED]");
        assertThat(masked).contains("verificationCode=[REDACTED]");
        assertThat(masked).contains("verification code [REDACTED]");
        assertThat(masked).contains("status=401");
        assertThat(masked).contains("durationMs=1234");
        assertThat(masked).contains("bookingCode=BK123456");
        assertThat(masked).doesNotContain("482910", "654321", "998877");
    }

    @Test
    void masksEmailsWithoutAffectingAnnotationsOrObjectHashes() {
        String raw = "Sending OTP to hoang.nguyen@example.com in @RestController "
                + "from ConverterSupplierByClassName@50dc49e1";

        String masked = SensitiveDataMasker.mask(raw);

        assertThat(masked).contains("[REDACTED_EMAIL]");
        assertThat(masked).contains("@RestController");
        assertThat(masked).contains("ConverterSupplierByClassName@50dc49e1");
        assertThat(masked).doesNotContain("hoang.nguyen@example.com");
    }

    @Test
    void maskingIsNullSafeAndIdempotent() {
        assertThat(SensitiveDataMasker.mask(null)).isNull();
        assertThat(SensitiveDataMasker.mask("")).isEmpty();

        String sample = "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.sig12345 "
                + "{\"password\":\"pw123\",\"otp\":\"123456\"} user=hoang@example.com";
        String once = SensitiveDataMasker.mask(sample);
        String twice = SensitiveDataMasker.mask(once);

        assertThat(twice).isEqualTo(once);
    }
}
