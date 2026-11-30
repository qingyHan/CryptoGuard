package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AnalysisServiceTest {

    @Mock
    private ClickHouseRepository clickHouseRepository;

    @Mock
    private FeatureModelRepository featureModelRepository;

    @Mock
    private AlertService alertService;

    @Test
    void insufficientIndicatorsAndSentimentDoNotManufactureNeutralMeasurements() {
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(), isNull(), eq(100)))
                .thenReturn(flatKlines("BTC-USDT", 2));
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);

        Map<String, Object> trend = service.getTrendAnalysis("BTC-USDT", 60);
        assertEquals("未知", trend.get("direction"));
        assertNull(trend.get("strength"));
        Map<String, Object> indicators = service.getTechnicalIndicators("BTC-USDT");
        assertNull(indicators.get("rsi"));
        assertNull(indicators.get("ma5"));
        assertNull(indicators.get("momentum"));
        assertNull(indicators.get("macd"));
        assertNull(indicators.get("bollinger"));
        assertNull(indicators.get("kdj"));
        Map<String, Object> sentiment = service.getMarketSentiment("BTC-USDT");
        assertEquals("INSUFFICIENT_DATA", sentiment.get("status"));
        assertNull(sentiment.get("score"));
        assertEquals(List.of(), sentiment.get("drivers"));
    }

    @Test
    void measuredFlatPricesKeepZeroMacdAndNeutralKdj() {
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(100)))
                .thenReturn(flatKlines("BTC-USDT", 40));
        Map<String, Object> indicators = new AnalysisService(clickHouseRepository, featureModelRepository, alertService)
                .getTechnicalIndicators("BTC-USDT");

        assertEquals(50.0d, indicators.get("rsi"));
        Map<?, ?> macd = (Map<?, ?>) indicators.get("macd");
        assertEquals(0.0d, macd.get("dif"));
        assertEquals(0.0d, macd.get("dea"));
        assertEquals(0.0d, macd.get("macd"));
        Map<?, ?> kdj = (Map<?, ?>) indicators.get("kdj");
        assertEquals(50.0d, ((Number) kdj.get("k")).doubleValue());
        assertEquals(50.0d, ((Number) kdj.get("d")).doubleValue());
        assertEquals(50.0d, ((Number) kdj.get("j")).doubleValue());
    }

    @Test
    void unavailableHistoricalReadDoesNotBecomeZeroVolatility() {
        RuntimeException failure = new com.crypto.api.exception.ClickHouseQueryException("canonical.kline.range",
                new org.springframework.dao.DataAccessResourceFailureException("synthetic outage"));
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), org.mockito.ArgumentMatchers.nullable(Integer.class)))
                .thenReturn(flatKlines("BTC-USDT", 60)).thenThrow(failure);
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);

        assertSame(failure, assertThrows(com.crypto.api.exception.ClickHouseQueryException.class,
                () -> service.getVolatilityAnalysis("BTC-USDT", 1)));
    }

    @Test
    void emptyVolatilityIsUnknownAndShortHistoryCannotSubstituteAnotherWindow() {
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), org.mockito.ArgumentMatchers.nullable(Integer.class)))
                .thenReturn(List.of()).thenReturn(flatKlines("BTC-USDT", 2));
        Map<String, Object> result = new AnalysisService(clickHouseRepository, featureModelRepository, alertService)
                .getVolatilityAnalysis("BTC-USDT", 1);

        assertNull(result.get("currentVolatility"));
        assertNull(result.get("averageVolatility"));
        assertEquals("未知", result.get("riskLevel"));
    }

    @Test
    void historicalVolatilityMeanIncludesARealZeroWindow() {
        List<KlineData> history = flatKlines("BTC-USDT", 120);
        for (int index = 0; index < 60; index++) {
            history.get(index).setClose(BigDecimal.valueOf(index % 2 == 0 ? 100 : 200));
        }
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), org.mockito.ArgumentMatchers.nullable(Integer.class)))
                .thenReturn(flatKlines("BTC-USDT", 60)).thenReturn(history);
        Map<String, Object> result = new AnalysisService(clickHouseRepository, featureModelRepository, alertService)
                .getVolatilityAnalysis("BTC-USDT", 1);

        // 59 个正负 log(2) 收益，两个等权观测窗中另一个为真实零波动。
        double expected = Math.log(2) * Math.sqrt(1.0d - 1.0d / (59.0d * 59.0d)) / 2.0d;
        assertEquals(0.0d, result.get("currentVolatility"));
        assertEquals(expected, ((Number) result.get("averageVolatility")).doubleValue(), 1e-12);
    }

    @Test
    void partialMarketOverviewKeepsTheFailedSymbolUnavailableWithoutAFakeRsi() {
        when(clickHouseRepository.queryCanonicalKlineData(any(), eq("1m"), any(), isNull(), eq(100)))
                .thenAnswer(call -> {
                    if ("BTC-USDT".equals(call.getArgument(0))) {
                        throw new com.crypto.api.exception.ClickHouseQueryException("canonical.kline.range",
                                new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
                    }
                    return flatKlines("ETH-USDT", 40);
                });
        List<Map<String, Object>> overview = new AnalysisService(clickHouseRepository, featureModelRepository, alertService)
                .getMarketOverview("BTC-USDT,ETH-USDT");

        assertEquals(false, overview.getFirst().get("available"));
        assertEquals("UNAVAILABLE", overview.getFirst().get("status"));
        assertFalse(overview.getFirst().containsKey("rsi"));
        assertEquals(true, overview.getLast().get("available"));
        assertEquals(50.0d, overview.getLast().get("rsi"));
    }

    private List<KlineData> flatKlines(String symbol, int size) {
        List<KlineData> rows = latestFirstKlines(symbol, size);
        rows.forEach(row -> {
            row.setOpen(BigDecimal.valueOf(100));
            row.setClose(BigDecimal.valueOf(100));
            row.setHigh(BigDecimal.valueOf(101));
            row.setLow(BigDecimal.valueOf(99));
        });
        return rows;
    }

    @ParameterizedTest
    @ValueSource(strings = {"gap", "invalidPrice"})
    void unqualifiedMinuteReturnsAreUnknownRatherThanZero(String problem) {
        List<KlineData> current = flatKlines("BTC-USDT", 2);
        if ("gap".equals(problem)) {
            current.getFirst().setOpenTime(current.getFirst().getOpenTime().plusMinutes(1));
        } else {
            current.getFirst().setClose(BigDecimal.ZERO);
        }
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), org.mockito.ArgumentMatchers.nullable(Integer.class)))
                .thenReturn(current).thenReturn(flatKlines("BTC-USDT", 60));

        Map<String, Object> result = new AnalysisService(clickHouseRepository, featureModelRepository, alertService)
                .getVolatilityAnalysis("BTC-USDT", 1);

        assertNull(result.get("currentVolatility"));
        assertEquals("未知", result.get("riskLevel"));
        assertEquals(0.0d, result.get("averageVolatility"));
    }

    @Test
    void getTrendAnalysisShouldUseCanonicalKlineRepository() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(100)))
                .thenReturn(latestFirstKlines("BTC-USDT", 30));

        Map<String, Object> trend = service.getTrendAnalysis("BTC-USDT", 60);

        assertEquals("BTC-USDT", trend.get("symbol"));
        assertEquals(30, trend.get("dataPoints"));
        verify(clickHouseRepository).queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(100));
    }

    @Test
    void getCorrelationAnalysisShouldUseCanonicalCloseSeries() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(10000)))
                .thenReturn(latestFirstKlines("BTC-USDT", 5));
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("ETH-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(10000)))
                .thenReturn(latestFirstKlines("ETH-USDT", 5));

        Map<String, Object> correlation = service.getCorrelationAnalysis("BTC-USDT", "ETH-USDT", 24);

        assertEquals("BTC-USDT", correlation.get("symbol1"));
        assertEquals("ETH-USDT", correlation.get("symbol2"));
        assertTrue(correlation.get("correlation") instanceof Double);
        verify(clickHouseRepository).queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(10000));
        verify(clickHouseRepository).queryCanonicalKlineData(
                eq("ETH-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(10000));
    }

    @Test
    void getCorrelationAnalysisShouldExposeInsufficientDataInsteadOfFabricatingCorrelation() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(10000)))
                .thenReturn(List.of(kline("BTC-USDT", LocalDateTime.of(2026, 4, 30, 10, 0), BigDecimal.TEN)));
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("ETH-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(10000)))
                .thenReturn(List.of(kline("ETH-USDT", LocalDateTime.of(2026, 4, 30, 10, 0), BigDecimal.TEN)));

        Map<String, Object> result = service.getCorrelationAnalysis("BTC-USDT", "ETH-USDT", 24);

        assertEquals("INSUFFICIENT_DATA", result.get("status"));
        assertEquals(0, result.get("sampleCount"));
        assertEquals(null, result.get("correlation"));
        assertEquals("数据不足", result.get("interpretation"));
    }

    @Test
    void getTrendAnalysisShouldUseUtcLookbackBoundary() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
            when(clickHouseRepository.queryCanonicalKlineData(
                    eq("BTC-USDT"), eq("1m"), any(LocalDateTime.class), isNull(), eq(100)))
                    .thenReturn(latestFirstKlines("BTC-USDT", 30));

            service.getTrendAnalysis("BTC-USDT", 60);

            ArgumentCaptor<LocalDateTime> startCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(clickHouseRepository).queryCanonicalKlineData(
                    eq("BTC-USDT"), eq("1m"), startCaptor.capture(), isNull(), eq(100));

            LocalDateTime capturedStart = startCaptor.getValue();
            LocalDateTime expected = DateTimeUtil.nowUtc().minusMinutes(60);
            assertTrue(Math.abs(Duration.between(expected, capturedStart).getSeconds()) <= 3);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void getMultiTimeframeConfluenceShouldReturnBuyWhenHigherFramesAlignBullish() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        LocalDateTime ts = LocalDateTime.of(2026, 4, 30, 10, 0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                featureRow("1m", 58.0d, 0.6d, "UP", ts),
                featureRow("5m", 61.0d, 0.8d, "UP", ts.minusMinutes(1)),
                featureRow("15m", 64.0d, 1.1d, "UP", ts.minusMinutes(2)),
                featureRow("1h", 66.0d, 1.4d, "UP", ts.minusMinutes(3))));

        Map<String, Object> result = service.getMultiTimeframeConfluence("BTC-USDT");

        assertEquals("BTC-USDT", result.get("symbol"));
        assertEquals("BUY", result.get("signal"));
        assertEquals("BULLISH", result.get("dominantDirection"));
        assertEquals("STRONG_CONFLUENCE", result.get("status"));
        assertEquals(4, result.get("availableCount"));
        assertTrue(((List<?>) result.get("missingTimeframes")).isEmpty());
    }

    @Test
    void getMultiTimeframeConfluenceShouldFlagShortTermDivergence() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        LocalDateTime ts = LocalDateTime.of(2026, 4, 30, 10, 0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                featureRow("1m", 62.0d, 0.7d, "UP", ts),
                featureRow("5m", 51.0d, 0.1d, "FLAT", ts.minusMinutes(1)),
                featureRow("15m", 38.0d, -0.6d, "DOWN", ts.minusMinutes(2)),
                featureRow("1h", 35.0d, -0.9d, "DOWN", ts.minusMinutes(3))));

        Map<String, Object> result = service.getMultiTimeframeConfluence("BTC-USDT");

        assertEquals("DIVERGENCE", result.get("status"));
        assertEquals("HOLD", result.get("signal"));
        assertEquals("BEARISH", result.get("dominantDirection"));
        assertTrue(((List<?>) result.get("riskFlags")).contains("SHORT_TERM_DIVERGENCE"));
    }

    @Test
    void getRealtimeRiskDecisionShouldReturnBoundedLongIntentWhenConfluenceIsStrong() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        LocalDateTime ts = LocalDateTime.of(2026, 4, 30, 10, 0);
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(1)))
                .thenReturn(List.of(kline("BTC-USDT", ts, new BigDecimal("100"))));
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                featureRow("1m", 58.0d, 0.6d, "UP", ts),
                featureRow("5m", 61.0d, 0.8d, "UP", ts.minusMinutes(1)),
                featureRow("15m", 64.0d, 1.1d, "UP", ts.minusMinutes(2)),
                featureRow("1h", 66.0d, 1.4d, "UP", ts.minusMinutes(3))));

        Map<String, Object> result = service.getRealtimeRiskDecision("BTC-USDT", new BigDecimal("10000"), 1.0d);

        assertEquals("READY", result.get("decisionStatus"));
        assertEquals("OPEN_LONG", result.get("action"));
        assertEquals("LONG", result.get("side"));
        assertEquals("MEDIUM", result.get("riskLevel"));
        Map<?, ?> orderIntent = (Map<?, ?>) result.get("orderIntent");
        assertEquals(new BigDecimal("99.20000000"), orderIntent.get("stopLossPrice"));
        assertEquals(new BigDecimal("101.60000000"), orderIntent.get("takeProfitPrice"));
        assertEquals(new BigDecimal("5000.00"), orderIntent.get("positionNotional"));
        assertEquals(new BigDecimal("40.00"), orderIntent.get("maxLossAmount"));
        assertEquals(true, orderIntent.get("cappedByMaxNotional"));
    }

    @Test
    void getRealtimeRiskDecisionShouldBlockWhenConfluenceDiverges() {
        AnalysisService service = new AnalysisService(clickHouseRepository, featureModelRepository, alertService);
        LocalDateTime ts = LocalDateTime.of(2026, 4, 30, 10, 0);
        when(clickHouseRepository.queryCanonicalKlineData(
                eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(1)))
                .thenReturn(List.of(kline("BTC-USDT", ts, new BigDecimal("100"))));
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                featureRow("1m", 62.0d, 0.7d, "UP", ts),
                featureRow("5m", 51.0d, 0.1d, "FLAT", ts.minusMinutes(1)),
                featureRow("15m", 38.0d, -0.6d, "DOWN", ts.minusMinutes(2)),
                featureRow("1h", 35.0d, -0.9d, "DOWN", ts.minusMinutes(3))));

        Map<String, Object> result = service.getRealtimeRiskDecision("BTC-USDT", new BigDecimal("10000"), 1.0d);

        assertEquals("BLOCKED", result.get("decisionStatus"));
        assertEquals("NO_TRADE", result.get("action"));
        assertEquals("CRITICAL", result.get("riskLevel"));
        assertTrue(((List<?>) result.get("reasons")).contains("RISK_FLAG_BLOCKED"));
    }

    private List<KlineData> latestFirstKlines(String symbol, int count) {
        LocalDateTime base = LocalDateTime.of(2026, 4, 21, 10, 0);
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(index -> kline(symbol, base.minusMinutes(index), BigDecimal.valueOf(100 + count - index)))
                .toList();
    }

    private KlineData kline(String symbol, LocalDateTime openTime, BigDecimal close) {
        return KlineData.builder()
                .symbol(symbol)
                .interval("1m")
                .openTime(openTime)
                .closeTime(openTime.plusMinutes(1))
                .open(close.subtract(BigDecimal.ONE))
                .high(close.add(BigDecimal.ONE))
                .low(close.subtract(BigDecimal.valueOf(2)))
                .close(close)
                .volume(BigDecimal.valueOf(1000))
                .quoteVolume(BigDecimal.valueOf(100_000))
                .trades(100)
                .insertTime(openTime.plusMinutes(1))
                .build();
    }

    private Map<String, Object> featureRow(String timeframe, double rsi, double macd, String trend, LocalDateTime ts) {
        return Map.of(
                "std_symbol", "BTC-USDT",
                "timeframe", timeframe,
                "rsi", rsi,
                "macd", macd,
                "vol", 1000.0d,
                "trend", trend,
                "feature_version", "technical-" + timeframe + "-v1",
                "latest_ts", ts);
    }
}
