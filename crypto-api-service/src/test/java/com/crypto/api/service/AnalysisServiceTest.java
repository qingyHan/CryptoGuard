package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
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
