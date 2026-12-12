package com.example.busbooking.observability;

import ch.qos.logback.classic.pattern.ThrowableProxyConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * Logback throwable converter that masks sensitive values inside exception messages and stack traces.
 */
public final class MaskingThrowableConverter extends ThrowableProxyConverter {
    @Override
    public String convert(ILoggingEvent event) {
        String rendered = super.convert(event);
        if (rendered == null || rendered.isEmpty()) {
            return "";
        }
        return SensitiveDataMasker.mask(rendered);
    }
}
