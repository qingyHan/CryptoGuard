package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DqMetricsServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private SourceHealthService sourceHealthService;
    private FusionPriceEngine fusionPriceEngine;
    private SimpleMeterRegistry meterRegistry;
    private DqMetricsService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        sourceHealthService = mock(SourceHealthService.class);
        fusionPriceEngine = mock(FusionPriceEngine.class);
        meterRegistry = new SimpleMeterRegistry();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new DqMetricsService(
                redisTemplate,
                sourceHealthService,
                fusionPriceEngine,
                meterRegistry);
    }

    @Test
    void updateShouldStopBeforePublishingMisleadingRatesWhenRedisIncrementHasNoResult() {
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn("65000.00");
        when(fusionPriceEngine.toBigDecimal("65000.00")).thenReturn(new BigDecimal("65000.00"));
        when(valueOperations.increment("monitor:dq:total", 1L)).thenReturn(null);

        service.updateDqMetrics("BTC-USDT",
                TradeEvent.builder().price(new BigDecimal("65010.00")).build());

        assertEquals(1.0, meterRegistry.counter("collector.dq.events").count());
        verify(valueOperations, never()).set(anyString(), any());
    }

    @Test
    void updateShouldPublishRatesWhenQualifiedBenchmarkExistsAndNotDiluteDenominatorWithoutBenchmark() {
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn("65000.00");
        when(fusionPriceEngine.toBigDecimal("65000.00")).thenReturn(new BigDecimal("65000.00"));
        when(valueOperations.increment("monitor:dq:total", 1L)).thenReturn(10L);
        when(valueOperations.get("monitor:dq:outliers")).thenReturn("2");

        service.updateDqMetrics("BTC-USDT",
                TradeEvent.builder().price(new BigDecimal("65010.00")).build());

        verify(valueOperations).set("monitor:dq:outlier_rate", "0.200000");
        verify(valueOperations, never()).set(eq("monitor:dq:missing_rate"), anyString());

        when(valueOperations.get("market:price:fused:ETH-USDT")).thenReturn(null);
        when(fusionPriceEngine.toBigDecimal(null)).thenReturn(null);

        service.updateDqMetrics("ETH-USDT",
                TradeEvent.builder().price(new BigDecimal("3200.00")).build());

        assertEquals(1.0, meterRegistry.counter("collector.dq.unverifiable").count());
        verify(valueOperations, times(1)).increment("monitor:dq:total", 1L);
        verify(valueOperations, times(1)).set("monitor:dq:outlier_rate", "0.200000");
    }

    @Test
    void missingSourceMetricsReadQualifiedGlobalCoverageAndKeepUnknownSeparateFromZero() {
        when(sourceHealthService.currentMissingRate()).thenReturn(null);
        assertTrue(Double.isNaN(meterRegistry.get("collector.dq.missing_rate").gauge().value()));
        assertEquals(0.0d, meterRegistry.get("collector.dq.coverage.available").gauge().value());

        when(sourceHealthService.currentMissingRate()).thenReturn(0.0d);
        assertEquals(0.0d, meterRegistry.get("collector.dq.missing_rate").gauge().value());
        assertEquals(1.0d, meterRegistry.get("collector.dq.coverage.available").gauge().value());

        when(sourceHealthService.currentMissingRate()).thenReturn(1.0d);
        assertEquals(1.0d, meterRegistry.get("collector.dq.missing_rate").gauge().value());
    }

}
