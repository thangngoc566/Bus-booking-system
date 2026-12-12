package com.example.busbooking.observability;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * Logback message converter that masks sensitive values from formatted log messages.
 */
public final class MaskingMessageConverter extends MessageConverter {
    @Override
    public String convert(ILoggingEvent event) {
        String formatted = super.convert(event);
        if (formatted == null || formatted.isEmpty()) {
            return "";
        }
        return SensitiveDataMasker.mask(formatted);
    }
}
