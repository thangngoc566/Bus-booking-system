package com.example.busbooking.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ObservabilityMetricsConfigTest {

    @Test
    void commonTagsCustomizerAttachesApplicationTag() {
        var config = new ObservabilityMetricsConfig();
        var registry = new SimpleMeterRegistry();

        config.observabilityCommonTags("busbooking").customize(registry);
        Counter counter = Counter.builder("busbooking.test.counter").register(registry);
        counter.increment();

        assertThat(counter.getId().getTag("application")).isEqualTo("busbooking");
    }

    @Test
    void httpUriCardinalityGuardCapsDistinctUriTags() {
        var config = new ObservabilityMetricsConfig();
        var registry = new SimpleMeterRegistry();
        registry.config().meterFilter(config.httpUriCardinalityGuard());

        int attempts = ObservabilityMetricsConfig.MAX_HTTP_URI_TAGS + 20;
        for (int i = 0; i < attempts; i++) {
            registry.timer(ObservabilityMetricsConfig.HTTP_SERVER_REQUESTS_METRIC, "uri", "/api/unknown/" + i);
        }

        long registeredTimers = registry.find(ObservabilityMetricsConfig.HTTP_SERVER_REQUESTS_METRIC)
                .timers()
                .size();
        assertThat(registeredTimers).isEqualTo(ObservabilityMetricsConfig.MAX_HTTP_URI_TAGS);
    }

    @Test
    void cacheMetricsRecorderTracksHitsMissesRatioEvictionsAndFallbacks() {
        var registry = new SimpleMeterRegistry();
        var recorder = new CacheMetricsRecorder(registry);

        assertThat(recorder.hitRatio("trips")).isZero();

        recorder.recordHit("trips");
        recorder.recordHit("trips");
        recorder.recordHit("trips");
        recorder.recordMiss("trips");
        recorder.recordEviction("trips");
        recorder.recordFallback("trips");

        recorder.recordMiss("locations");
        recorder.recordMiss("locations");

        recorder.recordHit("   ");
        recorder.recordMiss(null);

        assertThat(recorder.hitRatio("trips")).isCloseTo(0.75, within(1e-9));
        assertThat(recorder.hitRatio("locations")).isZero();
        assertThat(recorder.hitRatio("unknown")).isCloseTo(0.5, within(1e-9));

        Counter tripHits = registry.find(CacheMetricsRecorder.CACHE_REQUESTS_METRIC)
                .tag("cache", "trips")
                .tag("result", "hit")
                .counter();
        Counter tripMisses = registry.find(CacheMetricsRecorder.CACHE_REQUESTS_METRIC)
                .tag("cache", "trips")
                .tag("result", "miss")
                .counter();
        Counter tripEvictions = registry.find(CacheMetricsRecorder.CACHE_EVICTIONS_METRIC)
                .tag("cache", "trips")
                .counter();
        Counter tripFallbacks = registry.find(CacheMetricsRecorder.CACHE_FALLBACKS_METRIC)
                .tag("cache", "trips")
                .counter();
        Gauge tripRatioGauge = registry.find(CacheMetricsRecorder.CACHE_HIT_RATIO_METRIC)
                .tag("cache", "trips")
                .gauge();
        Gauge unknownRatioGauge = registry.find(CacheMetricsRecorder.CACHE_HIT_RATIO_METRIC)
                .tag("cache", "unknown")
                .gauge();

        assertThat(tripHits).isNotNull();
        assertThat(tripHits.count()).isEqualTo(3.0);
        assertThat(tripMisses).isNotNull();
        assertThat(tripMisses.count()).isEqualTo(1.0);
        assertThat(tripEvictions).isNotNull();
        assertThat(tripEvictions.count()).isEqualTo(1.0);
        assertThat(tripFallbacks).isNotNull();
        assertThat(tripFallbacks.count()).isEqualTo(1.0);
        assertThat(tripRatioGauge).isNotNull();
        assertThat(tripRatioGauge.value()).isCloseTo(0.75, within(1e-9));
        assertThat(unknownRatioGauge).isNotNull();
        assertThat(unknownRatioGauge.value()).isCloseTo(0.5, within(1e-9));
    }
}
