package com.crypto.collector.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FusionPriceEngineTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private SourceHealthService sourceHealthService;
    @Mock
    private FusedTickerClickHouseWriter fusedTickerClickHouseWriter;

    @SuppressWarnings("unchecked")
    @Test
    void updateFusedMarketStateShouldPublishRealtimePriceOnlyWhenPriceChanges() {
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.9"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(okxQuote);
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(binanceQuote);
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        FusionPriceEngine engine = new FusionPriceEngine(redisTemplate, sourceHealthService, fusedTickerClickHouseWriter);

        int firstSources = engine.updateFusedMarketState("BTC-USDT");
        int secondSources = engine.updateFusedMarketState("BTC-USDT");

        assertEquals(2, firstSources);
        assertEquals(2, secondSources);

        verify(sourceHealthService, times(2)).updateSourceCoverageMetrics(eq("BTC-USDT"), org.mockito.ArgumentMatchers.anyList());
        verify(fusedTickerClickHouseWriter, times(2)).write(org.mockito.ArgumentMatchers.argThat(snapshot ->
                "BTC-USDT".equals(snapshot.stdSymbol())
                        && new BigDecimal("100").compareTo(snapshot.fusedPrice()) == 0
                        && snapshot.sourcePrices().size() == 2
                        && snapshot.sourceWeights().size() == 2));
        verify(valueOperations, times(2))
                .set(eq("market:price:fused:BTC-USDT"), eq(new BigDecimal("100")), eq(2L), eq(java.util.concurrent.TimeUnit.MINUTES));
        verify(valueOperations, times(2))
                .set(eq("monitor:dq:avg_score"), eq(new BigDecimal("0.95000000")));
        verify(redisTemplate, times(1)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), org.mockito.ArgumentMatchers.any(Map.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(redisTemplate).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), payloadCaptor.capture());
        Map<String, Object> payload = payloadCaptor.getValue();
        assertEquals("BTC-USDT", payload.get("symbol"));
        assertEquals("fused", payload.get("source"));
        assertEquals(new BigDecimal("100"), payload.get("price"));
        assertEquals(new BigDecimal("100"), payload.get("lastPrice"));
        assertNotNull(payload.get("timestamp"));
        assertTrue(payload.containsKey("confidence"));
    }
}
