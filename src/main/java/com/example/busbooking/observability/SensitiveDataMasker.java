package com.example.busbooking.observability;

import java.util.regex.Pattern;

/**
 * Redacts sensitive credentials, JWTs, OTP verification codes, and email addresses
 * from log lines and rendered stack traces before output.
 */
public final class SensitiveDataMasker {
    private static final Pattern JSON_SECRET_PATTERN = Pattern.compile(
            "(?i)\"([a-z0-9_.-]*(?:password|passwd|secret|token|authorization)[a-z0-9_.-]*)\"\\s*:\\s*\"[^\"]*\"");
    private static final Pattern JSON_OTP_PATTERN = Pattern.compile(
            "(?i)\"(otp|verification_?code|verify_?code|code)\"\\s*:\\s*\"?\\d{4,8}\"?");
    private static final Pattern BEARER_TOKEN_PATTERN = Pattern.compile(
            "(?i)\\bBearer\\s+[A-Za-z0-9\\-_=]+(?:\\.[A-Za-z0-9\\-_=]+){0,2}");
    private static final Pattern RAW_JWT_PATTERN = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}\\b");
    private static final Pattern KV_SECRET_PATTERN = Pattern.compile(
            "(?i)\\b([a-z0-9_.-]*(?:password|passwd|secret|access_token|refresh_token|authorization|token))\\s*([=:])\\s*(?!\\[REDACTED\\]|Bearer\\s+\\[REDACTED\\])([^\\s,;&\"'}\\]\\)]+)");
    private static final Pattern KV_OTP_PATTERN = Pattern.compile(
            "(?i)\\b(otp|verification_?code|verify_?code)\\s*([=:])\\s*[\"']?(?!\\[REDACTED\\])([A-Za-z0-9-]{4,12})[\"']?");
    private static final Pattern PROSE_OTP_PATTERN = Pattern.compile(
            "(?i)\\b(otp|verification code)\\s+(\\d{4,8})\\b");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}\\b");

    private SensitiveDataMasker() {
    }

    /**
     * Masks sensitive fields in the supplied text while leaving null/empty inputs unchanged.
     */
    public static String mask(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String result = JSON_SECRET_PATTERN.matcher(input).replaceAll("\"$1\":\"[REDACTED]\"");
        result = JSON_OTP_PATTERN.matcher(result).replaceAll("\"$1\":\"[REDACTED]\"");
        result = BEARER_TOKEN_PATTERN.matcher(result).replaceAll("Bearer [REDACTED]");
        result = RAW_JWT_PATTERN.matcher(result).replaceAll("[REDACTED_JWT]");
        result = KV_SECRET_PATTERN.matcher(result).replaceAll("$1$2[REDACTED]");
        result = KV_OTP_PATTERN.matcher(result).replaceAll("$1$2[REDACTED]");
        result = PROSE_OTP_PATTERN.matcher(result).replaceAll("$1 [REDACTED]");
        result = EMAIL_PATTERN.matcher(result).replaceAll("[REDACTED_EMAIL]");
        return result;
    }
}
