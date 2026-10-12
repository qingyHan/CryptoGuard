package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    private SimpleMeterRegistry meterRegistry;
    private DqMetricsService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        sourceHealthService = mock(SourceHealthService.class);
        meterRegistry = new SimpleMeterRegistry();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new DqMetricsService(
                redisTemplate,
                sourceHealthService,
                mock(FusionPriceEngine.class),
                meterRegistry);
    }

    @Test
    void updateShouldStopBeforePublishingMisleadingRatesWhenRedisIncrementHasNoResult() {
        when(valueOperations.increment("monitor:dq:total", 1L)).thenReturn(null);

        service.updateDqMetrics("BTC-USDT", TradeEvent.builder().build(), 2);

        assertEquals(1.0, meterRegistry.counter("collector.dq.events").count());
        verify(valueOperations, never()).set(anyString(), any());
    }

    @Test
    void updateShouldPublishRatesFromOneConsistentRedisSnapshot() {
        when(valueOperations.increment("monitor:dq:total", 1L)).thenReturn(10L);
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("monitor:dq:outliers")).thenReturn("2");
        when(sourceHealthService.getSymbolHealth("BTC-USDT")).thenReturn(null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);

        service.updateDqMetrics("BTC-USDT", TradeEvent.builder().build(), 2);

        verify(valueOperations).set("monitor:dq:outlier_rate", "0.200000");
        verify(valueOperations).set("monitor:dq:missing_rate", "0.333333");
    }

}
