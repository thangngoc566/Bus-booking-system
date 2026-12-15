package com.example.busbooking.security;

import com.example.busbooking.business.command.VerifyEmailCommand;
import com.example.busbooking.business.port.notification.EmailVerificationSender;
import com.example.busbooking.business.port.repository.EmailVerificationRepository;
import com.example.busbooking.business.service.EmailVerificationService;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.enums.UserStatus;
import com.example.busbooking.domain.exception.InvalidAuthInputException;
import com.example.busbooking.domain.exception.InvalidVerificationCodeException;
import com.example.busbooking.domain.exception.VerificationRateLimitException;
import com.example.busbooking.domain.model.Role;
import com.example.busbooking.domain.model.User;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OtpSecurityHardeningTest {
    private static final Instant NOW = Instant.parse("2026-10-22T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String OTP_SECRET = Base64.getEncoder()
            .encodeToString("phase2-c-otp-secret-key-32-bytes".getBytes(StandardCharsets.UTF_8));

    private final EmailVerificationRepository repository = mock(EmailVerificationRepository.class);
    private final EmailVerificationSender sender = mock(EmailVerificationSender.class);
    private final HmacVerificationCodeProvider codes = new HmacVerificationCodeProvider(OTP_SECRET);
    private final EmailVerificationService service = new EmailVerificationService(repository, codes, sender, CLOCK);

    @Test
    void rejectsMalformedNonAsciiWhitespaceAndInjectionOtpBeforeTouchingRepository() {
        assertThatThrownBy(() -> service.verify(null))
                .isInstanceOf(InvalidVerificationCodeException.class);

        List<String> invalidCodes = List.of(
                "",
                "12345",
                "1234567",
                "12345a",
                " 123456",
                "123456 ",
                "123\n456",
                "b\n123456",
                "\u0661\u0662\u0663\u0664\u0665\u0666",
                "' OR '1'='1");

        for (String badCode : invalidCodes) {
            assertThatThrownBy(() -> service.verify(new VerifyEmailCommand("alice@example.com", badCode)))
                    .isInstanceOf(InvalidVerificationCodeException.class);
        }
        assertThatThrownBy(() -> service.verify(new VerifyEmailCommand("alice@example.com", null)))
                .isInstanceOf(InvalidVerificationCodeException.class);

        verifyNoInteractions(repository);
    }

    @Test
    void rejectsNewlineInjectedEmailBeforeDigestComputation() {
        assertThatThrownBy(() -> service.verify(new VerifyEmailCommand("a\nb@example.com", "123456")))
                .isInstanceOf(InvalidAuthInputException.class);

        verifyNoInteractions(repository);
    }

    @Test
    void preventsCrossAccountOtpReplayAndNormalizesEmailCaseAndPadding() {
        String aliceDigest = codes.digest("alice@example.com", "482910");
        String bobDigest = codes.digest("bob@example.com", "482910");
        assertThat(aliceDigest).isNotEqualTo(bobDigest);

        var command = new VerifyEmailCommand("  ALICE@EXAMPLE.COM  ", "482910");
        assertThat(command.toString()).isEqualTo("VerifyEmailCommand[REDACTED]");
        assertThat(command.toString()).doesNotContain("482910", "ALICE@EXAMPLE.COM");

        when(repository.verify(anyString(), anyString(), any(), anyInt())).thenReturn(true);
        service.verify(command);

        verify(repository).verify("alice@example.com", aliceDigest, CLOCK, EmailVerificationService.MAX_ATTEMPTS);
    }

    @Test
    void preventsEmailEnumerationOnResendForUnknownOrVerifiedAccounts() {
        when(repository.replace(anyString(), anyString(), any(), any(), any()))
                .thenReturn(EmailVerificationRepository.ResendResult.IGNORED);

        service.resend("nobody@example.com");

        verify(repository).replace(
                eq("nobody@example.com"),
                anyString(),
                eq(NOW),
                eq(NOW.plus(EmailVerificationService.CODE_TTL)),
                eq(EmailVerificationService.RESEND_COOLDOWN));
        verifyNoInteractions(sender);
    }

    @Test
    void enforcesResendCooldownWithoutSendingDuplicateEmail() {
        when(repository.replace(anyString(), anyString(), any(), any(), any()))
                .thenReturn(EmailVerificationRepository.ResendResult.TOO_SOON);

        assertThatThrownBy(() -> service.resend("alice@example.com"))
                .isInstanceOf(VerificationRateLimitException.class);

        verify(repository).replace(
                eq("alice@example.com"),
                anyString(),
                eq(NOW),
                eq(NOW.plus(EmailVerificationService.CODE_TTL)),
                eq(Duration.ofSeconds(60)));
        verifyNoInteractions(sender);
    }

    @Test
    void storesOnlyHmacDigestWithTenMinuteTtlAndGeneratesFullSixDigitSpace() {
        User pendingUser = new User(10L, "Alice", "alice@example.com", "bcrypt-hash", "0901234567",
                new Role(1L, RoleName.USER), UserStatus.ACTIVE, false, NOW, NOW);
        when(repository.createPending(any(), anyString(), any(), any())).thenReturn(pendingUser);

        service.register(pendingUser);

        var digestCaptor = ArgumentCaptor.forClass(String.class);
        var expiresCaptor = ArgumentCaptor.forClass(Instant.class);
        var sentCodeCaptor = ArgumentCaptor.forClass(String.class);

        verify(repository).createPending(
                eq(pendingUser),
                digestCaptor.capture(),
                eq(NOW),
                expiresCaptor.capture());
        verify(sender).send(eq("alice@example.com"), sentCodeCaptor.capture(), eq(NOW.plus(Duration.ofMinutes(10))));

        String storedDigest = digestCaptor.getValue();
        String rawCode = sentCodeCaptor.getValue();
        assertThat(rawCode).matches("[0-9]{6}");
        assertThat(storedDigest).matches("[a-f0-9]{64}");
        assertThat(storedDigest).isEqualTo(codes.digest("alice@example.com", rawCode));
        assertThat(storedDigest).doesNotContain(rawCode);
        assertThat(expiresCaptor.getValue()).isEqualTo(NOW.plus(Duration.ofMinutes(10)));

        Set<String> sampleCodes = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String candidate = codes.generate();
            assertThat(candidate).matches("[0-9]{6}");
            sampleCodes.add(candidate);
        }
        assertThat(sampleCodes.size()).isGreaterThanOrEqualTo(180);
    }
}
