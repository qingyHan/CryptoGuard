package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveFeaturePolicyTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 4, 30, 10, 0);

    @ParameterizedTest
    @CsvSource({"1m,3", "5m,7", "15m,17", "1h,62"})
    void acceptsThePeriodPlusDelayBoundaryAndRejectsOlderMissingOrFutureObservations(String timeframe, long minutes) {
        LiveFeaturePolicy policy = new LiveFeaturePolicy(new ModelProperties());
        LocalDateTime boundary = NOW.minusMinutes(minutes);
        assertTrue(policy.isCurrent(timeframe, boundary, NOW));
        assertFalse(policy.isCurrent(timeframe, boundary.minusNanos(1), NOW));
        assertFalse(policy.isCurrent(timeframe, NOW.plusNanos(1), NOW));
        assertFalse(policy.isCurrent(timeframe, null, NOW));
    }

    @Test
    void processingDelayIsConfigurableWithoutInventingAnUnsupportedPeriod() {
        ModelProperties properties = new ModelProperties();
        properties.setFeatureProcessingDelayMs(30_000L);
        LiveFeaturePolicy policy = new LiveFeaturePolicy(properties,
                Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        assertTrue(policy.isCurrent("1m", NOW.minusSeconds(90), policy.nowUtc()));
        assertFalse(policy.isCurrent("1m", NOW.minusSeconds(91), policy.nowUtc()));
        assertFalse(policy.isCurrent("2m", NOW, NOW));
        assertFalse(policy.isCurrent(null, NOW, NOW));
    }

    @Test
    void anObservedStartDoesNotMakeAnUnclosedOrUnavailableFeatureUsable() {
        LiveFeaturePolicy policy = new LiveFeaturePolicy(new ModelProperties());
        LocalDateTime start = NOW.minusMinutes(2);
        LocalDateTime close = start.plusSeconds(59);
        assertTrue(policy.isCurrent("1m", start, close, NOW, NOW));
        assertFalse(policy.isCurrent("1m", start, null, NOW, NOW));
        assertFalse(policy.isCurrent("1m", start, close, null, NOW));
        assertFalse(policy.isCurrent("1m", start, NOW.plusSeconds(1), NOW.plusSeconds(1), NOW));
        assertFalse(policy.isCurrent("1m", start, close, close.minusNanos(1), NOW));
        assertFalse(policy.isCurrent("1m", start, start.minusNanos(1), close, NOW));
    }
}
