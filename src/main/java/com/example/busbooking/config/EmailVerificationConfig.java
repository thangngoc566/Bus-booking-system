package com.example.busbooking.config;

import com.example.busbooking.business.port.notification.EmailVerificationSender;
import com.example.busbooking.business.port.repository.EmailVerificationRepository;
import com.example.busbooking.business.port.security.VerificationCodeProvider;
import com.example.busbooking.business.service.EmailVerificationService;
import com.example.busbooking.notification.EmailDeliveryProperties;
import com.example.busbooking.notification.RedisStreamEmailVerificationSender;
import com.example.busbooking.notification.RedisStreamOtpWorker;
import com.example.busbooking.notification.ResilientEmailVerificationSender;
import com.example.busbooking.notification.SmtpEmailVerificationSender;
import com.example.busbooking.security.HmacVerificationCodeProvider;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import java.time.Clock;

@Configuration
@EnableConfigurationProperties(EmailDeliveryProperties.class)
public class EmailVerificationConfig {
    @Bean
    public VerificationCodeProvider verificationCodeProvider(@Value("${auth.email-otp-secret}") String secret) {
        return new HmacVerificationCodeProvider(secret);
    }

    @Bean
    public EmailVerificationSender emailVerificationSender(
            JavaMailSender sender,
            @Value("${auth.mail-from}") String from,
            EmailDeliveryProperties deliveryProperties,
            ResilienceProperties resilienceProperties,
            BulkheadRegistry bulkheadRegistry,
            CircuitBreakerRegistry circuitBreakerRegistry,
            RetryRegistry retryRegistry,
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectProvider<MeterRegistry> meterProvider) {
        EmailVerificationSender baseSender = resilientSmtpSender(
                sender, from, resilienceProperties, bulkheadRegistry, circuitBreakerRegistry, retryRegistry);
        if ("async".equalsIgnoreCase(deliveryProperties.getDeliveryMode())) {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis != null) {
                return new RedisStreamEmailVerificationSender(
                        redis, deliveryProperties, baseSender, meterProvider.getIfAvailable());
            }
        }
        return baseSender;
    }

    @Bean
    @ConditionalOnProperty(prefix = "busbooking.email", name = "delivery-mode", havingValue = "async")
    public RedisStreamOtpWorker redisStreamOtpWorker(
            JavaMailSender sender,
            @Value("${auth.mail-from}") String from,
            EmailDeliveryProperties deliveryProperties,
            ResilienceProperties resilienceProperties,
            BulkheadRegistry bulkheadRegistry,
            CircuitBreakerRegistry circuitBreakerRegistry,
            RetryRegistry retryRegistry,
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectProvider<MeterRegistry> meterProvider,
            Clock clock) {
        EmailVerificationSender targetSender = resilientSmtpSender(
                sender, from, resilienceProperties, bulkheadRegistry, circuitBreakerRegistry, retryRegistry);
        return new RedisStreamOtpWorker(
                redisProvider.getIfAvailable(),
                deliveryProperties,
                targetSender,
                clock,
                meterProvider.getIfAvailable());
    }

    @Bean
    public EmailVerificationService emailVerificationService(EmailVerificationRepository repository,
            VerificationCodeProvider codes, EmailVerificationSender sender, Clock clock) {
        return new EmailVerificationService(repository, codes, sender, clock);
    }

    private static EmailVerificationSender resilientSmtpSender(
            JavaMailSender sender,
            String from,
            ResilienceProperties resilienceProperties,
            BulkheadRegistry bulkheadRegistry,
            CircuitBreakerRegistry circuitBreakerRegistry,
            RetryRegistry retryRegistry) {
        EmailVerificationSender smtp = new SmtpEmailVerificationSender(sender, from);
        return resilienceProperties.isEnabled()
                ? new ResilientEmailVerificationSender(smtp, bulkheadRegistry, circuitBreakerRegistry, retryRegistry)
                : smtp;
    }
}
