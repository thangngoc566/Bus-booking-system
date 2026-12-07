package com.example.busbooking.phase2;

import com.example.busbooking.business.port.notification.EmailVerificationSender;
import com.example.busbooking.domain.exception.EmailDeliveryException;
import com.example.busbooking.notification.EmailDeliveryProperties;
import com.example.busbooking.notification.RedisStreamEmailVerificationSender;
import com.example.busbooking.notification.RedisStreamOtpWorker;
import com.example.busbooking.security.ratelimit.AuthRateLimitProperties;
import com.example.busbooking.security.ratelimit.AuthRequestRateLimiter;
import com.example.busbooking.security.ratelimit.RedisAuthRequestRateLimiter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.connection.stream.StringRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedisDistributedRateLimiterAndStreamTest {

    @Test
    @SuppressWarnings("unchecked")
    void redisRateLimiter_enforcesQuotaAndFallsBackLocallyWhenRedisUnavailable() {
        AuthRateLimitProperties props = new AuthRateLimitProperties();
        props.setWindowSeconds(60);
        props.setRegisterLimit(2);
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        AuthRequestRateLimiter fallback = new AuthRequestRateLimiter(props, clock);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        RedisAuthRequestRateLimiter limiter = new RedisAuthRequestRateLimiter(props, redis, fallback, meters);

        when(redis.execute(any(), anyList(), any())).thenReturn(List.of(1L, 60L));
        var d1 = limiter.consume("203.0.113.10", "/api/auth/register");
        assertTrue(d1.allowed());

        when(redis.execute(any(), anyList(), any())).thenReturn(List.of(3L, 42L));
        var d3 = limiter.consume("203.0.113.10", "/api/auth/register");
        assertFalse(d3.allowed());
        assertEquals(42L, d3.retryAfterSeconds());

        // Redis outage must gracefully fall back to local limiter
        when(redis.execute(any(), anyList(), any())).thenThrow(new QueryTimeoutException("Redis down"));
        var dFallback = limiter.consume("203.0.113.11", "/api/auth/register");
        assertTrue(dFallback.allowed());
        assertEquals(1.0, meters.counter("busbooking.ratelimit.fallback", "reason", "QueryTimeoutException").count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisStreamSender_enqueuesOrFallsBackToSyncOnRedisError() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(streamOps);

        EmailDeliveryProperties props = new EmailDeliveryProperties();
        props.setDeliveryMode("async");
        EmailVerificationSender fallback = mock(EmailVerificationSender.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        RedisStreamEmailVerificationSender sender = new RedisStreamEmailVerificationSender(redis, props, fallback, meters);
        Instant exp = Instant.parse("2027-01-01T01:00:00Z");

        sender.send("alice@example.com", "123456", exp);
        verify(streamOps).add(any(StringRecord.class));
        verify(fallback, never()).send(any(), any(), any());
        assertEquals(1.0, meters.counter("busbooking.email.queue.enqueued").count());

        when(streamOps.add(any(StringRecord.class))).thenThrow(new QueryTimeoutException("Redis down"));
        sender.send("bob@example.com", "654321", exp);
        verify(fallback).send("bob@example.com", "654321", exp);
        assertEquals(1.0, meters.counter("busbooking.email.queue.fallback").count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisStreamWorker_deliversRetriesAndNeverWritesRawOtpToDlq() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(streamOps);

        EmailDeliveryProperties props = new EmailDeliveryProperties();
        props.setMaxDeliveryAttempts(2);
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        EmailVerificationSender delegate = mock(EmailVerificationSender.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        RedisStreamOtpWorker worker = new RedisStreamOtpWorker(redis, props, delegate, clock, meters);

        // 1. Successful delivery
        RecordId okId = RecordId.of("1-0");
        MapRecord<String, Object, Object> okRecord = StreamRecords.newRecord()
                .in(props.getStreamKey())
                .withId(okId)
                .ofMap(Map.of(
                        "email", "ok@example.com",
                        "code", "112233",
                        "expiresAtEpochMs", String.valueOf(clock.instant().plusSeconds(300).toEpochMilli()),
                        "attempt", "1"
                ));
        when(streamOps.read(any(org.springframework.data.redis.connection.stream.Consumer.class), any(), any()))
                .thenReturn(List.of(okRecord));

        assertEquals(1, worker.pollOnce());
        verify(delegate).send(eq("ok@example.com"), eq("112233"), any());
        verify(streamOps).acknowledge(props.getStreamKey(), props.getConsumerGroup(), okId);
        verify(streamOps).delete(props.getStreamKey(), okId);

        // 2. Final failure at maxDeliveryAttempts -> moves metadata to DLQ WITHOUT raw OTP code
        String rawSecretOtp = "998877";
        RecordId failId = RecordId.of("2-0");
        MapRecord<String, Object, Object> failRecord = StreamRecords.newRecord()
                .in(props.getStreamKey())
                .withId(failId)
                .ofMap(Map.of(
                        "email", "fail@example.com",
                        "code", rawSecretOtp,
                        "expiresAtEpochMs", String.valueOf(clock.instant().plusSeconds(300).toEpochMilli()),
                        "attempt", "2"
                ));
        doThrow(new EmailDeliveryException()).when(delegate).send(eq("fail@example.com"), eq(rawSecretOtp), any());
        when(streamOps.read(any(org.springframework.data.redis.connection.stream.Consumer.class), any(), any()))
                .thenReturn(List.of(failRecord));

        worker.pollOnce();

        ArgumentCaptor<StringRecord> dlqCaptor = ArgumentCaptor.forClass(StringRecord.class);
        verify(streamOps).add(dlqCaptor.capture());
        StringRecord dlqEntry = dlqCaptor.getValue();
        assertEquals(props.getDlqStreamKey(), dlqEntry.getStream());
        assertFalse(dlqEntry.getValue().containsKey("code"), "DLQ payload must never store OTP key");
        assertFalse(dlqEntry.getValue().toString().contains(rawSecretOtp), "DLQ payload must never leak raw OTP");
        verify(streamOps).acknowledge(props.getStreamKey(), props.getConsumerGroup(), failId);
        verify(streamOps).delete(props.getStreamKey(), failId);
    }
}
