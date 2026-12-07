package com.example.busbooking.notification;

import com.example.busbooking.business.port.notification.EmailVerificationSender;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class RedisStreamOtpWorker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(RedisStreamOtpWorker.class);

    private final StringRedisTemplate redis;
    private final EmailDeliveryProperties properties;
    private final EmailVerificationSender resilientSender;
    private final Clock clock;
    private final Counter deliveredCounter;
    private final Counter retriedCounter;
    private final Counter dlqCounter;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile ScheduledExecutorService scheduler;

    public RedisStreamOtpWorker(StringRedisTemplate redis,
                                EmailDeliveryProperties properties,
                                EmailVerificationSender resilientSender,
                                Clock clock,
                                MeterRegistry meters) {
        this.redis = redis;
        this.properties = properties;
        this.resilientSender = resilientSender;
        this.clock = clock != null ? clock : Clock.systemUTC();
        MeterRegistry registry = meters != null ? meters : new SimpleMeterRegistry();
        this.deliveredCounter = Counter.builder("busbooking.email.queue.delivered")
                .description("OTP email jobs delivered by Redis Stream worker")
                .register(registry);
        this.retriedCounter = Counter.builder("busbooking.email.queue.retried")
                .description("OTP email jobs re-enqueued after delivery failure")
                .register(registry);
        this.dlqCounter = Counter.builder("busbooking.email.queue.dlq")
                .description("OTP email jobs moved to dead-letter stream without raw OTP")
                .register(registry);
    }

    @Override
    public void start() {
        if (redis == null || !running.compareAndSet(false, true)) {
            return;
        }
        ensureConsumerGroup();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "redis-otp-worker");
            thread.setDaemon(true);
            return thread;
        });
        long delayMs = Math.max(50L, properties.getPollIntervalMs());
        this.scheduler.scheduleWithFixedDelay(this::pollSafely, delayMs, delayMs, TimeUnit.MILLISECONDS);
        log.info("Started RedisStreamOtpWorker stream={} group={} consumer={}",
                properties.getStreamKey(), properties.getConsumerGroup(), properties.getConsumerName());
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ScheduledExecutorService exec = this.scheduler;
        if (exec != null) {
            exec.shutdownNow();
            this.scheduler = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    void ensureConsumerGroup() {
        try {
            redis.execute((RedisCallback<Void>) (RedisConnection connection) -> {
                connection.streamCommands().xGroupCreate(
                        properties.getStreamKey().getBytes(StandardCharsets.UTF_8),
                        properties.getConsumerGroup(),
                        ReadOffset.from("0-0"),
                        true);
                return null;
            });
        } catch (Exception ex) {
            if (!isBusyGroup(ex)) {
                log.warn("Could not initialize consumer group {}: {}", properties.getConsumerGroup(), ex.getMessage());
            }
        }
    }

    private void pollSafely() {
        if (!running.get()) {
            return;
        }
        try {
            pollOnce();
        } catch (Exception ex) {
            log.warn("RedisStreamOtpWorker poll error: {}", ex.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public int pollOnce() {
        if (redis == null) {
            return 0;
        }
        int rateLimit = Math.max(1, properties.getMaxRatePerSecond());
        int batchLimit = Math.max(1, Math.min(properties.getBatchSize(), rateLimit));
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                Consumer.from(properties.getConsumerGroup(), properties.getConsumerName()),
                StreamReadOptions.empty().count(batchLimit),
                StreamOffset.create(properties.getStreamKey(), ReadOffset.lastConsumed()));
        if (records == null || records.isEmpty()) {
            return 0;
        }
        long minSpacingMs = Math.max(0L, 1000L / rateLimit);
        int processed = 0;
        for (MapRecord<String, Object, Object> record : records) {
            processRecord(record);
            processed++;
            if (minSpacingMs > 0 && processed < records.size()) {
                try {
                    Thread.sleep(minSpacingMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return processed;
    }

    private void processRecord(MapRecord<String, Object, Object> record) {
        Map<Object, Object> body = record.getValue();
        String email = stringVal(body.get("email"));
        String code = stringVal(body.get("code"));
        Instant expiresAt = parseInstant(stringVal(body.get("expiresAtEpochMs")));
        int attempt = parseAttempt(stringVal(body.get("attempt")));

        if (email == null || code == null || expiresAt == null) {
            moveToDlq(record, email, expiresAt, attempt, "MALFORMED_MESSAGE");
            return;
        }
        if (expiresAt.isBefore(clock.instant())) {
            moveToDlq(record, email, expiresAt, attempt, "OTP_EXPIRED");
            return;
        }
        try {
            resilientSender.send(email, code, expiresAt);
            ackAndDelete(record);
            deliveredCounter.increment();
        } catch (Exception ex) {
            int maxAttempts = Math.max(1, properties.getMaxDeliveryAttempts());
            if (attempt < maxAttempts) {
                redis.opsForStream().add(StreamRecords.string(Map.of(
                        "email", email,
                        "code", code,
                        "expiresAtEpochMs", String.valueOf(expiresAt.toEpochMilli()),
                        "attempt", String.valueOf(attempt + 1)
                )).withStreamKey(properties.getStreamKey()));
                ackAndDelete(record);
                retriedCounter.increment();
                log.warn("Re-enqueued OTP delivery attempt={} recipient={}",
                        attempt + 1, ResilientEmailVerificationSender.maskEmail(email));
            } else {
                moveToDlq(record, email, expiresAt, attempt, ex.getClass().getSimpleName());
            }
        }
    }

    private void moveToDlq(MapRecord<String, Object, Object> record,
                           String email,
                           Instant expiresAt,
                           int attempt,
                           String reason) {
        // Deliberately exclude raw OTP code from DLQ metadata.
        redis.opsForStream().add(StreamRecords.string(Map.of(
                "maskedEmail", ResilientEmailVerificationSender.maskEmail(email),
                "expiresAtEpochMs", expiresAt != null ? String.valueOf(expiresAt.toEpochMilli()) : "",
                "attempt", String.valueOf(attempt),
                "reason", reason != null ? reason : "UNKNOWN",
                "failedAtEpochMs", String.valueOf(clock.instant().toEpochMilli()),
                "originalRecordId", record.getId().getValue()
        )).withStreamKey(properties.getDlqStreamKey()));
        ackAndDelete(record);
        dlqCounter.increment();
        log.error("Moved OTP job to DLQ recipient={} attempt={} reason={}",
                ResilientEmailVerificationSender.maskEmail(email), attempt, reason);
    }

    private void ackAndDelete(MapRecord<String, Object, Object> record) {
        redis.opsForStream().acknowledge(properties.getStreamKey(), properties.getConsumerGroup(), record.getId());
        redis.opsForStream().delete(properties.getStreamKey(), record.getId());
    }

    private static boolean isBusyGroup(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor.getMessage() != null && cursor.getMessage().contains("BUSYGROUP")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static String stringVal(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.ofEpochMilli(Long.parseLong(value.trim()));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int parseAttempt(String value) {
        if (value == null || value.isBlank()) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(value.trim()));
        } catch (NumberFormatException ex) {
            return 1;
        }
    }
}
