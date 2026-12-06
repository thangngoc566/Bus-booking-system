package com.example.busbooking.notification;

import com.example.busbooking.business.port.notification.EmailVerificationSender;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.Map;

public class RedisStreamEmailVerificationSender implements EmailVerificationSender {
    private static final Logger log = LoggerFactory.getLogger(RedisStreamEmailVerificationSender.class);

    private final StringRedisTemplate redis;
    private final EmailDeliveryProperties properties;
    private final EmailVerificationSender syncFallback;
    private final Counter enqueuedCounter;
    private final Counter fallbackCounter;

    public RedisStreamEmailVerificationSender(StringRedisTemplate redis,
                                              EmailDeliveryProperties properties,
                                              EmailVerificationSender syncFallback,
                                              MeterRegistry meters) {
        this.redis = redis;
        this.properties = properties;
        this.syncFallback = syncFallback;
        MeterRegistry registry = meters != null ? meters : new SimpleMeterRegistry();
        this.enqueuedCounter = Counter.builder("busbooking.email.queue.enqueued")
                .description("OTP email jobs pushed onto Redis Stream")
                .register(registry);
        this.fallbackCounter = Counter.builder("busbooking.email.queue.fallback")
                .description("OTP email jobs that fell back to synchronous delivery")
                .register(registry);
    }

    @Override
    public void send(String email, String code, Instant expiresAt) {
        if (redis == null) {
            fallbackCounter.increment();
            syncFallback.send(email, code, expiresAt);
            return;
        }
        try {
            Map<String, String> payload = Map.of(
                    "email", email,
                    "code", code,
                    "expiresAtEpochMs", String.valueOf(expiresAt.toEpochMilli()),
                    "attempt", "1"
            );
            redis.opsForStream().add(StreamRecords.string(payload).withStreamKey(properties.getStreamKey()));
            enqueuedCounter.increment();
        } catch (Exception ex) {
            fallbackCounter.increment();
            log.warn("Failed to enqueue OTP email for recipient={} into Redis Stream, falling back to sync: {}",
                    ResilientEmailVerificationSender.maskEmail(email), ex.getMessage());
            syncFallback.send(email, code, expiresAt);
        }
    }
}
