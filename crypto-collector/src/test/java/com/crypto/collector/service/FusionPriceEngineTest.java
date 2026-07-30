package com.crypto.collector.service;

import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * {@link FusionPriceEngine} 的单元测试，验证动态加权及安全防线。
 *
 * @author Antigravity
 */
@ExtendWith(MockitoExtension.class)
class FusionPriceEngineTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private SourceHealthService sourceHealthService;
    @Mock
    private FusedTickerClickHouseWriter fusedTickerClickHouseWriter;

    private FusionPriceEngine engine;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(valueOperations.get(argThat((String key) ->
                key != null && key.startsWith("cognition:trust:deviation:")))).thenReturn(null);
        engine = new FusionPriceEngine(redisTemplate, sourceHealthService, fusedTickerClickHouseWriter);
    }

    @Test
    void updateFusedMarketStateShouldPublishRealtimePriceOnlyWhenPriceChanges() {
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.9"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        // Stub trust scores as null to test default static weight fallback
        when(valueOperations.get("cognition:trust:okx:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("cognition:trust:binance:BTC-USDT")).thenReturn(null);

        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        int firstSources = engine.updateFusedMarketState("BTC-USDT");
        int secondSources = engine.updateFusedMarketState("BTC-USDT");

        assertEquals(2, firstSources);
        assertEquals(2, secondSources);

        verify(sourceHealthService, times(2)).updateSourceCoverageMetrics(eq("BTC-USDT"), anyList());
        verify(fusedTickerClickHouseWriter, times(2)).write(argThat(snapshot ->
                "BTC-USDT".equals(snapshot.stdSymbol())
                        && new BigDecimal("100").compareTo(snapshot.fusedPrice()) == 0
                        && snapshot.sourcePrices().size() == 2
                        && snapshot.sourceWeights().size() == 2));
        verify(valueOperations, times(2))
                .set(eq("market:price:fused:BTC-USDT"), eq("100"), eq(2L), eq(TimeUnit.MINUTES));
        // avg_score 以纯字符串写入（与其它 DQ 指标同口径，避免类型化序列化致 api 侧解析失败）
        verify(valueOperations, times(2))
                .set(eq("monitor:dq:avg_score"), eq("0.95000000"));
        verify(redisTemplate, times(1)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), any());

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), payloadCaptor.capture());
        Map<String, Object> payload = JsonUtil.fromJsonToMap(payloadCaptor.getValue());
        assertEquals("BTC-USDT", payload.get("symbol"));
        assertEquals("fused", payload.get("source"));
        assertEquals(0, new BigDecimal("100").compareTo(engine.toBigDecimal(payload.get("price"))));
        assertEquals(0, new BigDecimal("100").compareTo(engine.toBigDecimal(payload.get("lastPrice"))));
        assertNotNull(payload.get("timestamp"));
        assertTrue(payload.containsKey("confidence"));
    }

    @Test
    void updateFusedMarketStateShouldPublishPerSourceDqInFusedPayload() {
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.8"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("cognition:trust:okx:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("cognition:trust:binance:BTC-USDT")).thenReturn(null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        engine.updateFusedMarketState("BTC-USDT");

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("market:fused:BTC-USDT"), payloadCaptor.capture(), eq(2L), eq(TimeUnit.MINUTES));
        Map<String, Object> fusedPayload = JsonUtil.fromJsonToMap(payloadCaptor.getValue());
        Map<String, BigDecimal> sourceDq = sourceDqFrom(fusedPayload);
        assertNotNull(sourceDq, "fused payload 应包含逐源 dqScore");
        assertEquals(2, sourceDq.size());
        assertEquals(0, new BigDecimal("1.0").compareTo(sourceDq.get("okx")));
        assertEquals(0, new BigDecimal("0.8").compareTo(sourceDq.get("binance")));
        assertTrue(fusedPayload.get("sourceTrust") instanceof Map<?, ?>,
                "融合事实应暴露实际参与权重计算的综合信任因子");
    }

    @Test
    void crossSourceDeviationShouldReduceSuspectSourceWeight() {
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", BigDecimal.ONE);
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("110"),
                "dqScore", BigDecimal.ONE);

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("cognition:trust:okx:BTC-USDT")).thenReturn("1.0");
        when(valueOperations.get("cognition:trust:binance:BTC-USDT")).thenReturn("1.0");
        when(valueOperations.get("cognition:trust:deviation:binance:BTC-USDT"))
                .thenReturn(System.currentTimeMillis() + "|3.5");
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(2);
        when(sourceHealthService.coverageRatio(anyInt(), eq(2))).thenCallRealMethod();

        engine.updateFusedMarketState("BTC-USDT");

        verify(fusedTickerClickHouseWriter).write(argThat(snapshot ->
                new BigDecimal("100").compareTo(snapshot.fusedPrice()) == 0
                        && snapshot.sourceWeights().get("binance")
                        .compareTo(snapshot.sourceWeights().get("okx")) < 0));
    }

    @Test
    void staleOrMalformedDeviationSignalShouldFailOpen() {
        long now = 1_700_000_000_000L;

        assertEquals(0, BigDecimal.ONE.compareTo(FusionPriceEngine.deviationTrustFactor(
                (now - 121_000L) + "|9.0", now, 120_000L,
                new BigDecimal("3"), new BigDecimal("0.25"), new BigDecimal("0.8"))));
        assertEquals(0, BigDecimal.ONE.compareTo(FusionPriceEngine.deviationTrustFactor(
                "invalid", now, 120_000L,
                new BigDecimal("3"), new BigDecimal("0.25"), new BigDecimal("0.8"))));
    }

    @Test
    void testDynamicTrustWeightFusion() {
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> bybitQuote = Map.of(
                "price", new BigDecimal("102"),
                "dqScore", new BigDecimal("1.0"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(JsonUtil.toJson(bybitQuote));

        // Binance has high trust (1.0), OKX has lower trust (0.8), Bybit has very low trust (0.3)
        when(valueOperations.get("cognition:trust:okx:BTC-USDT")).thenReturn("0.8");
        when(valueOperations.get("cognition:trust:binance:BTC-USDT")).thenReturn("1.0");
        when(valueOperations.get("cognition:trust:bybit:BTC-USDT")).thenReturn("0.3");

        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        int sources = engine.updateFusedMarketState("BTC-USDT");
        assertEquals(3, sources);

        // okx weight = 1.00 * 1.0 * 0.8 = 0.8
        // binance weight = 1.05 * 1.0 * 1.0 = 1.05
        // bybit weight = 0.95 * 1.0 * 0.3 = 0.285
        // Total weight = 2.135. Half weight = 1.0675.
        // Sorted: OKX (100, 0.8), Binance (101, 1.05), Bybit (102, 0.285)
        // Cum weights: OKX (0.8 < 1.0675), OKX + Binance (1.85 >= 1.0675)
        // Weighted median should be Binance (101)
        verify(fusedTickerClickHouseWriter).write(argThat(snapshot ->
                "BTC-USDT".equals(snapshot.stdSymbol())
                        && new BigDecimal("101").compareTo(snapshot.fusedPrice()) == 0));
    }

    private static Map<String, BigDecimal> sourceDqFrom(Map<String, Object> fusedPayload) {
        Map<String, BigDecimal> result = new java.util.LinkedHashMap<>();
        if (fusedPayload.get("sourceDq") instanceof Map<?, ?> sourceDq) {
            sourceDq.forEach((key, value) -> {
                if (key != null && value != null) {
                    result.put(String.valueOf(key), new BigDecimal(String.valueOf(value)));
                }
            });
        }
        return result;
    }

    @Test
    void testTrustScoreLowBarrierThresholdBlock() {
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("1.0"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        // OKX trust is high (1.0), Binance trust is extremely low (0.15 <= 0.2 threshold), should be blocked (weight = 0)
        when(valueOperations.get("cognition:trust:okx:BTC-USDT")).thenReturn("1.0");
        when(valueOperations.get("cognition:trust:binance:BTC-USDT")).thenReturn("0.15");

        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        int sources = engine.updateFusedMarketState("BTC-USDT");
        assertEquals(2, sources);

        // Binance is blocked (weight = 0), only OKX (weight = 1.0) contributes.
        // Weighted median price must be OKX (100)
        verify(fusedTickerClickHouseWriter).write(argThat(snapshot ->
                "BTC-USDT".equals(snapshot.stdSymbol())
                        && new BigDecimal("100").compareTo(snapshot.fusedPrice()) == 0
                        && snapshot.sourceWeights().get("binance").compareTo(BigDecimal.ZERO) == 0));
    }

    @Test
    void testRedisFailureFallbackToStaticWeight() {
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.9"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        // Simulate Redis throwing connection exception
        when(valueOperations.get("cognition:trust:okx:BTC-USDT")).thenThrow(new RuntimeException("Redis connection timed out"));
        when(valueOperations.get("cognition:trust:binance:BTC-USDT")).thenReturn(null);

        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        int sources = engine.updateFusedMarketState("BTC-USDT");
        assertEquals(2, sources);

        // Should fall back to static weights (no crash, warning logged, unblocked)
        // Weighted median price should still be OKX (100)
        verify(fusedTickerClickHouseWriter).write(argThat(snapshot ->
                "BTC-USDT".equals(snapshot.stdSymbol())
                        && new BigDecimal("100").compareTo(snapshot.fusedPrice()) == 0));
    }
}
