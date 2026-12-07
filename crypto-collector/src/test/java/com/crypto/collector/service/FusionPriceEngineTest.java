package com.crypto.collector.service;

import com.crypto.common.utils.JsonUtil;
import com.crypto.common.market.MarketQuotePolicy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.data.redis.core.script.RedisScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static com.crypto.common.constants.SourceConstants.SOURCE_BASE_WEIGHTS;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * {@link FusionPriceEngine} 的单元测试，验证动态加权及安全防线。
 *
 */
@ExtendWith(MockitoExtension.class)
class FusionPriceEngineTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private HashOperations<String, Object, Object> hashOperations;
    @Mock
    private SourceHealthService sourceHealthService;
    @Mock
    private FusedTickerClickHouseWriter fusedTickerClickHouseWriter;

    private FusionPriceEngine engine;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        lenient().when(valueOperations.get(argThat((String key) ->
                key != null && key.startsWith("cognition:trust:deviation:")))).thenReturn(null);
        engine = new FusionPriceEngine(redisTemplate, sourceHealthService, fusedTickerClickHouseWriter,
                new MarketQuotePolicy(120_000, 10_000), new SimpleMeterRegistry());
        lenient().when(redisTemplate.execute(anyLongScript(), anyList(), any(Object[].class))).thenReturn(1L);
    }

    private static RedisScript<Long> anyLongScript() {
        return any();
    }

    private List<String> trustKeys(String source) {
        return List.of("cognition:trust:" + source + ":BTC-USDT",
                "cognition:trust:event-time:" + source + ":BTC-USDT");
    }

    private void stubRollingTrust(String source, String score) {
        when(valueOperations.multiGet(trustKeys(source))).thenReturn(java.util.Arrays.asList(score,
                score == null ? null : String.valueOf(System.currentTimeMillis())));
    }

    @ParameterizedTest
    @CsvSource({"0,0", "-200000,1", "60000,1", ",1", "0,-1", "0,1.1"})
    void ineligibleInputsPublishUnavailableWithoutInventingAPrice(String offset, String quality) {
        Map<String, Object> input = new java.util.LinkedHashMap<>();
        input.put("price", new BigDecimal("80"));
        input.put("dqScore", new BigDecimal(quality));
        if (offset != null) input.put("eventTime", System.currentTimeMillis() + Long.parseLong(offset));
        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(input));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        assertEquals(0, engine.updateFusedMarketState("BTC-USDT"));

        verifyNoInteractions(fusedTickerClickHouseWriter);
        verify(hashOperations).delete("monitor:dq:avg_score", "BTC-USDT");
        var payload = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), payload.capture());
        var published = JsonUtil.fromJsonToMap(payload.getValue());
        assertEquals("UNAVAILABLE", published.get("availability"));
        assertEquals("BTC-USDT", published.get("symbol"));
        assertTrue(!published.containsKey("price") && !published.containsKey("fusedPrice"));
        verify(redisTemplate).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")),
                anyString(), eq("0"), eq("0"), anyString(), eq(""), eq("130000"));
    }

    @Test
    void fusedDeadlineIsBoundedByItsEarliestInputRatherThanCalculationTime() {
        long now = System.currentTimeMillis();
        long deadline = now + 5_000;
        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(Map.of(
                "price", 100, "dqScore", 1, "eventTime", now - 10_000, "validUntil", deadline)));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(Map.of(
                "price", 101, "dqScore", 1, "eventTime", now - 20_000, "validUntil", now + 20_000)));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(2);
        when(sourceHealthService.coverageRatio(2, 2)).thenReturn(BigDecimal.ONE);

        assertEquals(2, engine.updateFusedMarketState("BTC-USDT"));

        var payload = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")),
                anyString(), eq("1"), eq(String.valueOf(deadline)), payload.capture(), anyString(), anyString());
        var state = JsonUtil.fromJsonToMap(payload.getValue());
        assertEquals(deadline, ((Number) state.get("validUntil")).longValue());
        assertEquals("AVAILABLE", state.get("availability"));
        assertEquals(2, ((Number) state.get("connectedSourceCount")).intValue());
        assertEquals(SOURCE_BASE_WEIGHTS.size(),
                ((Number) state.get("selectedSourceCount")).intValue());
        assertEquals(Map.of("okx", now - 10_000, "binance", now - 20_000), state.get("sourceEventTimes"));
    }

    @Test
    void unchangedPriceStillPublishesTrustExpiryAndNewSourceTime() {
        long now = System.currentTimeMillis();
        when(valueOperations.get("market:source:okx:BTC-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("price", 100, "dqScore", 1, "eventTime", now - 1000)),
                        JsonUtil.toJson(Map.of("price", 100, "dqScore", 1, "eventTime", now)));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        when(valueOperations.multiGet(trustKeys("okx")))
                .thenReturn(List.of("1", String.valueOf(now)))
                .thenReturn(List.of("1", String.valueOf(now - 600_000)));
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(1);
        when(sourceHealthService.coverageRatio(anyInt(), eq(1))).thenCallRealMethod();
        engine.updateFusedMarketState("BTC-USDT");
        engine.updateFusedMarketState("BTC-USDT");
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate, times(2)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), sent.capture());
        Map<String, Object> first = JsonUtil.fromJsonToMap(sent.getAllValues().get(0));
        Map<String, Object> second = JsonUtil.fromJsonToMap(sent.getAllValues().get(1));
        assertEquals(first.get("price"), second.get("price"));
        assertEquals(Map.of("okx", now), second.get("sourceEventTimes"));
        Map<?, ?> trust = (Map<?, ?>) ((Map<?, ?>) second.get("sourceRollingTrust")).get("okx");
        assertEquals("STALE", trust.get("status"));
        assertTrue(trust.get("score") == null);
    }

    @Test
    void staleRollingTrustMustNotBlockCurrentQuoteOrClaimVerifiedTrust() {
        when(valueOperations.get("market:source:okx:BTC-USDT"))
                .thenReturn(JsonUtil.toJson(Map.of("price", 100, "dqScore", 1, "eventTime", System.currentTimeMillis())));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        doReturn(List.of("0.1", String.valueOf(System.currentTimeMillis() - 600_000)))
                .when(valueOperations).multiGet(List.of("cognition:trust:okx:BTC-USDT",
                        "cognition:trust:event-time:okx:BTC-USDT"));
        lenient().when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(1);
        lenient().when(sourceHealthService.coverageRatio(anyInt(), eq(1))).thenCallRealMethod();

        assertEquals(1, engine.updateFusedMarketState("BTC-USDT"));
        ArgumentCaptor<String> captured = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")), anyString(), eq("1"),
                anyString(), captured.capture(), anyString(), anyString());
        Map<?, ?> trust = (Map<?, ?>) ((Map<?, ?>) JsonUtil.fromJsonToMap(captured.getValue())
                .get("sourceRollingTrust")).get("okx");
        assertEquals("STALE", trust.get("status"));
        assertEquals("1", trust.get("effectiveFactor").toString());
        assertTrue(trust.get("score") == null);
    }

    @ParameterizedTest
    @CsvSource({"0,1700000000000,CURRENT", "1,1699999700000,CURRENT",
            "0.1,1699999699999,STALE", "0.5,1700000000001,FUTURE",
            "-0.1,1700000000000,INVALID", "1.1,1700000000000,INVALID",
            "NaN,1700000000000,INVALID", "0.5,not-time,INVALID",
            "0.5,0,INVALID", "0.5,,MISSING", ",1700000000000,MISSING"})
    void rollingTrustRequiresValidScoreAndCurrentWindow(String score, String time, String status) {
        var trust = FusionPriceEngine.qualifyRollingTrust(java.util.Arrays.asList(score, time),
                1_700_000_000_000L, 300_000);
        assertEquals(status, trust.status());
        if ("CURRENT".equals(status)) {
            assertEquals(new BigDecimal(score), trust.score());
            assertEquals(trust.score(), trust.effectiveFactor());
        } else {
            assertTrue(trust.score() == null);
            assertEquals(BigDecimal.ONE, trust.effectiveFactor());
        }
    }

    @Test
    void rollingTrustAgeConfigurationMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> engine.setRollingTrustMaxAgeMs(0));
        assertThrows(IllegalArgumentException.class, () -> engine.setRollingTrustMaxAgeMs(-1));
    }

    @Test
    void updateFusedMarketStateShouldPublishEveryScheduledSnapshot() {
        Map<String, Object> okxQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.9"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        // Stub trust scores as null to test default static weight fallback
        stubRollingTrust("okx", null);
        stubRollingTrust("binance", null);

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
        verify(redisTemplate, times(2)).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")),
                anyString(), eq("1"), anyString(), anyString(), eq("100"), anyString());
        verify(hashOperations, times(2))
                .put(eq("monitor:dq:avg_score"), eq("BTC-USDT"), eq("0.95000000"));
        verify(redisTemplate, times(2)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), any());

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate, times(2)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), payloadCaptor.capture());
        Map<String, Object> payload = JsonUtil.fromJsonToMap(payloadCaptor.getValue());
        assertEquals("BTC-USDT", payload.get("symbol"));
        assertEquals("fused", payload.get("source"));
        assertEquals(0, new BigDecimal("100").compareTo(engine.toBigDecimal(payload.get("price"))));
        assertEquals(0, new BigDecimal("100").compareTo(engine.toBigDecimal(payload.get("lastPrice"))));
        assertNotNull(payload.get("timestamp"));
        assertTrue(payload.containsKey("confidence"));

        when(redisTemplate.convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), any()))
                .thenThrow(new IllegalStateException("publish unavailable")).thenReturn(1L);
        assertThrows(IllegalStateException.class, () -> engine.updateFusedMarketState("BTC-USDT"));
        engine.updateFusedMarketState("BTC-USDT");
        verify(redisTemplate, times(4)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), any());
    }

    @Test
    void sourceToFusedLatencyMustBeRecordedAtFusionBoundary() {
        long eventTime = System.currentTimeMillis() - 250L;
        Map<String, Object> okxQuote = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"),
                "eventTime", eventTime);

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        stubRollingTrust("okx", null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(1);
        when(sourceHealthService.coverageRatio(anyInt(), eq(1))).thenCallRealMethod();

        assertEquals(1, engine.updateFusedMarketState("BTC-USDT"));
        assertEquals(1, engine.updateFusedMarketState("BTC-USDT"));

        ArgumentCaptor<String> latencyCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(1)).set(eq("monitor:latency:source_to_fused:p95"), latencyCaptor.capture(),
                eq(2L), eq(TimeUnit.MINUTES));
        long observedLatency = Long.parseLong(latencyCaptor.getValue());
        assertTrue(observedLatency >= 200L && observedLatency < 5_000L,
                "融合边界延迟应来自报价 eventTime，而非固定常数或采集入口时间");

        ArgumentCaptor<String> stateCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate, times(2)).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")), anyString(), eq("1"),
                anyString(), stateCaptor.capture(), anyString(), anyString());
        for (String state : stateCaptor.getAllValues()) {
            assertEquals(Map.of("okx", eventTime), JsonUtil.fromJsonToMap(state).get("sourceEventTimes"),
                    "重复融合不得把源事件时间替换为快照时间");
        }
        ArgumentCaptor<String> pushCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate, times(2)).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), pushCaptor.capture());
        Map<String, Object> pushed = JsonUtil.fromJsonToMap(pushCaptor.getValue());
        assertEquals(Map.of("okx", eventTime), pushed.get("sourceEventTimes"));
        assertEquals(JsonUtil.fromJsonToMap(stateCaptor.getAllValues().get(0)).get("sourcePrices"),
                pushed.get("sourcePrices"));
    }

    @Test
    void fusedPayloadSaysTheThresholdsItWasFusedWith() {
        // FR-25：剔除与偏离惩罚的阈值只在采集端配置里，前端只能写死 0.2、3σ
        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"), "dqScore", new BigDecimal("1.0"))));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(null);
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        stubRollingTrust("okx", null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        engine.updateFusedMarketState("BTC-USDT");

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")), anyString(), eq("1"),
                anyString(), payloadCaptor.capture(), anyString(), anyString());
        Object thresholds = JsonUtil.fromJsonToMap(payloadCaptor.getValue()).get("thresholds");
        assertTrue(thresholds instanceof Map<?, ?>, "融合事实应带上本次使用的阈值");
        Map<?, ?> values = (Map<?, ?>) thresholds;
        assertEquals(0, new BigDecimal("0.2").compareTo(new BigDecimal(values.get("exclusionTrust").toString())));
        assertEquals(0, new BigDecimal("3.0").compareTo(new BigDecimal(values.get("deviationSigma").toString())));
        assertEquals(0, new BigDecimal("0.25").compareTo(new BigDecimal(values.get("deviationPenaltyPerSigma").toString())));
        assertEquals(0, new BigDecimal("0.80").compareTo(new BigDecimal(values.get("deviationMaxPenalty").toString())));
    }

    @Test
    void updateFusedMarketStateShouldPublishPerSourceDqInFusedPayload() {
        Map<String, Object> okxQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.8"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        stubRollingTrust("okx", null);
        stubRollingTrust("binance", null);
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        engine.updateFusedMarketState("BTC-USDT");

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).execute(anyLongScript(),
                eq(List.of("market:fused:BTC-USDT", "market:price:fused:BTC-USDT")), anyString(), eq("1"),
                anyString(), payloadCaptor.capture(), anyString(), anyString());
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
        Map<String, Object> okxQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"),
                "dqScore", BigDecimal.ONE);
        Map<String, Object> binanceQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("110"),
                "dqScore", BigDecimal.ONE);

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        stubRollingTrust("okx", "1.0");
        stubRollingTrust("binance", "1.0");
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
        Map<String, Object> okxQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> bybitQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("102"),
                "dqScore", new BigDecimal("1.0"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(JsonUtil.toJson(bybitQuote));

        // Binance has high trust (1.0), OKX has lower trust (0.8), Bybit has very low trust (0.3)
        stubRollingTrust("okx", "0.8");
        stubRollingTrust("binance", "1.0");
        stubRollingTrust("bybit", "0.3");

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
        Map<String, Object> okxQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("1.0"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        // OKX trust is high (1.0), Binance trust is extremely low (0.15 <= 0.2 threshold), should be blocked (weight = 0)
        stubRollingTrust("okx", "1.0");
        stubRollingTrust("binance", "0.15");

        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(3);
        when(sourceHealthService.coverageRatio(anyInt(), eq(3))).thenCallRealMethod();

        int sources = engine.updateFusedMarketState("BTC-USDT");
        assertEquals(1, sources);

        // Binance 被阻断后完全不进入报价集合，只有 OKX 参与融合。
        // Weighted median price must be OKX (100)
        verify(fusedTickerClickHouseWriter).write(argThat(snapshot ->
                "BTC-USDT".equals(snapshot.stdSymbol())
                        && new BigDecimal("100").compareTo(snapshot.fusedPrice()) == 0
                        && !snapshot.sourceWeights().containsKey("binance")));
    }

    @Test
    void blockedOrInvalidSourcesMustNotEnterFusionLatencySample() {
        long eventTime = System.currentTimeMillis() - 300L;
        Map<String, Object> accepted = Map.of(
                "price", new BigDecimal("100"),
                "dqScore", BigDecimal.ONE,
                "eventTime", eventTime);
        Map<String, Object> blocked = Map.of(
                "price", new BigDecimal("101"),
                "dqScore", BigDecimal.ONE,
                "eventTime", eventTime);

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(accepted));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(blocked));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);
        stubRollingTrust("okx", "1.0");
        stubRollingTrust("binance", "0.1");
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(2);
        when(sourceHealthService.coverageRatio(anyInt(), eq(2))).thenCallRealMethod();

        assertEquals(1, engine.updateFusedMarketState("BTC-USDT"));

        verify(valueOperations, times(1)).set(eq("monitor:latency:source_to_fused:p95"), anyString(),
                eq(2L), eq(TimeUnit.MINUTES));
    }

    @Test
    void testRedisFailureFallbackToStaticWeight() {
        Map<String, Object> okxQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("100"),
                "dqScore", new BigDecimal("1.0"));
        Map<String, Object> binanceQuote = Map.of("eventTime", System.currentTimeMillis(),
                "price", new BigDecimal("101"),
                "dqScore", new BigDecimal("0.9"));

        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(okxQuote));
        when(valueOperations.get("market:source:binance:BTC-USDT")).thenReturn(JsonUtil.toJson(binanceQuote));
        when(valueOperations.get("market:source:bybit:BTC-USDT")).thenReturn(null);

        // Simulate Redis throwing connection exception
        when(valueOperations.multiGet(trustKeys("okx"))).thenThrow(new RuntimeException("Redis connection timed out"));
        stubRollingTrust("binance", null);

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

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "true,true"})
    void triesClickHouseArchiveAfterRealtimeNotification(boolean notificationFails, boolean unexpectedArchiveError) {
        long now = System.currentTimeMillis();
        when(valueOperations.get("market:source:okx:BTC-USDT")).thenReturn(JsonUtil.toJson(Map.of(
                "price", 100, "dqScore", 1, "eventTime", now)));
        when(sourceHealthService.expectedSourcesForSymbol("BTC-USDT")).thenReturn(1);
        when(sourceHealthService.coverageRatio(1, 1)).thenReturn(BigDecimal.ONE);
        var jdbc = mock(JdbcTemplate.class);
        RuntimeException archiveFailure = unexpectedArchiveError
                ? new IllegalStateException("归档内部状态错误")
                : new DataAccessResourceFailureException("归档连接失败");
        when(jdbc.update(contains("INSERT INTO dws_fused_ticker_1s")))
                .thenThrow(archiveFailure);
        var notifyFailure = new DataAccessResourceFailureException("Redis 通知连接失败");
        if (notificationFails) {
            doThrow(notifyFailure).when(redisTemplate).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), anyString());
        }

        var metrics = new SimpleMeterRegistry();
        try {
            var publisher = new FusionPriceEngine(redisTemplate, sourceHealthService,
                    new ClickHouseFusedTickerWriter(jdbc, metrics, 60_000L),
                    new MarketQuotePolicy(120_000, 10_000), metrics);

            if (notificationFails) {
                assertSame(notifyFailure, assertThrows(DataAccessResourceFailureException.class,
                        () -> publisher.updateFusedMarketState("BTC-USDT")));
                if (unexpectedArchiveError) {
                    assertEquals(List.of(archiveFailure), List.of(notifyFailure.getSuppressed()));
                }
            } else {
                assertEquals(1, publisher.updateFusedMarketState("BTC-USDT"));
            }

            var payload = ArgumentCaptor.forClass(String.class);
            var order = inOrder(redisTemplate, jdbc);
            order.verify(redisTemplate).convertAndSend(eq(FusionPriceEngine.PRICE_CHANNEL), payload.capture());
            order.verify(jdbc).update(contains("INSERT INTO dws_fused_ticker_1s"));
            assertEquals("AVAILABLE", JsonUtil.fromJsonToMap(payload.getValue()).get("availability"));
            assertEquals(unexpectedArchiveError ? 0.0 : 1.0,
                    metrics.get("collector.fusion.archive.write.failures").counter().count());
        } finally {
            metrics.close();
        }
    }

    @Test
    void archivedQuoteSnapshotDoesNotChangeAfterItsProducerMutatesMaps() {
        var prices = new java.util.HashMap<>(Map.of("binance", BigDecimal.ONE));
        var weights = new java.util.HashMap<>(Map.of("binance", BigDecimal.ONE));
        var snapshot = new FusedTickerClickHouseWriter.FusedTickerSnapshot("BTC-USDT", BigDecimal.ONE,
                prices, weights, BigDecimal.ONE, java.time.Instant.EPOCH);
        prices.clear();
        weights.clear();
        assertEquals(BigDecimal.ONE, snapshot.sourcePrices().get("binance"));
        assertEquals(BigDecimal.ONE, snapshot.sourceWeights().get("binance"));
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> snapshot.sourceWeights().clear());
    }

}
