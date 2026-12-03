package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.monitoring.DqOutlierObservation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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
    void invalidStoredCountsClearTheGaugeWithoutInventingAnOutlierRate() {
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn("65000.00");
        when(fusionPriceEngine.toBigDecimal("65000.00")).thenReturn(new BigDecimal("65000.00"));
        when(redisTemplate.execute(any(), eq(List.of(DqOutlierObservation.KEY)), eq("0")))
                .thenReturn("0.25", null);
        TradeEvent normal = TradeEvent.builder().price(new BigDecimal("65010.00")).build();

        assertTrue(Double.isNaN(outlierGauge()));
        service.updateDqMetrics("BTC-USDT", normal);
        assertEquals(0.25d, outlierGauge());
        service.updateDqMetrics("BTC-USDT", normal);

        assertEquals(2.0d, meterRegistry.counter("collector.dq.events").count());
        assertTrue(Double.isNaN(outlierGauge()));
    }

    @Test
    void updateShouldPublishRatesWhenQualifiedBenchmarkExistsAndNotDiluteDenominatorWithoutBenchmark() {
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn("65000.00");
        when(fusionPriceEngine.toBigDecimal("65000.00")).thenReturn(new BigDecimal("65000.00"));
        when(redisTemplate.execute(any(), eq(List.of(DqOutlierObservation.KEY)), eq("0"))).thenReturn("0");

        service.updateDqMetrics("BTC-USDT",
                TradeEvent.builder().price(new BigDecimal("65010.00")).build());

        assertEquals(0.0d, outlierGauge());

        when(valueOperations.get("market:price:fused:ETH-USDT")).thenReturn(null);
        when(fusionPriceEngine.toBigDecimal(null)).thenReturn(null);

        service.updateDqMetrics("ETH-USDT",
                TradeEvent.builder().price(new BigDecimal("3200.00")).build());

        assertEquals(1.0, meterRegistry.counter("collector.dq.unverifiable").count());
        verify(redisTemplate, times(1)).execute(any(), eq(List.of(DqOutlierObservation.KEY)), eq("0"));
        assertEquals(0.0d, outlierGauge());
    }

    @Test
    void transportFailureIsReportedWithoutRetryAndTheNextSampleCanRecover() {
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn("65000.00");
        when(fusionPriceEngine.toBigDecimal("65000.00")).thenReturn(new BigDecimal("65000.00"));
        var failure = new RedisConnectionFailureException("synthetic Redis transport failure");
        when(redisTemplate.execute(any(), eq(List.of(DqOutlierObservation.KEY)), eq("1")))
                .thenReturn("0.25").thenThrow(failure).thenReturn("0.5");
        TradeEvent outlier = TradeEvent.builder().price(new BigDecimal("75000.00")).build();

        service.updateDqMetrics("BTC-USDT", outlier);
        assertEquals(0.25d, outlierGauge());
        assertSame(failure, assertThrows(RedisConnectionFailureException.class,
                () -> service.updateDqMetrics("BTC-USDT", outlier)));
        assertTrue(Double.isNaN(outlierGauge()));
        verify(redisTemplate, times(2)).execute(any(), eq(List.of(DqOutlierObservation.KEY)), eq("1"));
        service.updateDqMetrics("BTC-USDT", outlier);
        assertEquals(0.5d, outlierGauge());
        assertEquals(3.0d, meterRegistry.counter("collector.dq.outliers").count());

        when(valueOperations.get("market:price:fused:BTC-USDT")).thenThrow(failure);
        assertSame(failure, assertThrows(RedisConnectionFailureException.class,
                () -> service.updateDqMetrics("BTC-USDT", outlier)));
        assertTrue(Double.isNaN(outlierGauge()));
        verify(redisTemplate, times(3)).execute(any(), eq(List.of(DqOutlierObservation.KEY)), eq("1"));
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

    private double outlierGauge() {
        return meterRegistry.get("collector.dq.outlier_rate").gauge().value();
    }

}
