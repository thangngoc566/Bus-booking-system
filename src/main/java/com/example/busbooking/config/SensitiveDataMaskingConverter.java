package com.example.busbooking.config;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

import java.util.regex.Pattern;

public class SensitiveDataMaskingConverter extends MessageConverter {
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9\\-._~+/]+=*");
    private static final Pattern JWT_PATTERN =
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{6,}\\b");
    private static final Pattern JSON_SECRET_PATTERN = Pattern.compile(
            "(?i)\"(password|currentPassword|newPassword|secret|otp|verificationCode|token|accessToken|jwt|authorization)\"\\s*:\\s*\"[^\"]*\"");
    private static final Pattern KV_SECRET_PATTERN = Pattern.compile(
            "(?i)\\b(password|currentPassword|newPassword|secret|otp|verificationCode|token|accessToken|jwt)=([^\\s,;]+)");

    @Override
    public String convert(ILoggingEvent event) {
        return mask(event.getFormattedMessage());
    }

    public static String mask(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String sanitized = BEARER_PATTERN.matcher(raw).replaceAll("$1***");
        sanitized = JWT_PATTERN.matcher(sanitized).replaceAll("[REDACTED_JWT]");
        sanitized = JSON_SECRET_PATTERN.matcher(sanitized).replaceAll("\"$1\":\"***\"");
        sanitized = KV_SECRET_PATTERN.matcher(sanitized).replaceAll("$1=***");
        return sanitized;
    }

    public static String jsonEscape(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }

    public static class JsonEscapedMessageConverter extends MessageConverter {
        @Override
        public String convert(ILoggingEvent event) {
            return jsonEscape(mask(event.getFormattedMessage()));
        }
    }
}
