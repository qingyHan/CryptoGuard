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
}
