package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.MarketDataService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = MarketRealtimeController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
@SuppressWarnings("null")
class MarketRealtimeControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MarketDataService marketDataService;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    void qualifiedPricePreservesDeadlineAndGenerationInTheHttpContract() throws Exception {
        Instant deadline = Instant.ofEpochMilli(System.currentTimeMillis() + 60_000);
        long generation = deadline.toEpochMilli() - 60_000;
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "fusedPrice", new BigDecimal("63000"),
                "availability", "AVAILABLE", "validUntil", deadline, "generatedAt", generation,
                "timestamp", Instant.ofEpochMilli(generation)));

        mockMvc.perform(get("/api/market/price").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(63000))
                .andExpect(jsonPath("$.data.availability").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.validUntil").value(deadline.toString()))
                .andExpect(jsonPath("$.data.generatedAt").value(generation));
    }

    @Test
    void getPriceReturnsAnExplicitWithdrawalRatherThanAZeroPriceOrMissingSymbol() throws Exception {
        long generation = Instant.parse("2026-11-12T08:00:00Z").toEpochMilli();
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "availability", "UNAVAILABLE", "generatedAt", generation,
                "timestamp", Instant.ofEpochMilli(generation)));

        mockMvc.perform(get("/api/market/price").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.availability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.generatedAt").value(generation))
                .andExpect(jsonPath("$.data.price").doesNotExist());
    }

    @Test
    void withdrawnSpreadHasNoInventedZeroMeasurements() throws Exception {
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "availability", "UNAVAILABLE", "generatedAt", 100L));
        mockMvc.perform(get("/api/market/spread").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.generatedAt").value(100))
                .andExpect(jsonPath("$.data.highSourcePrice").doesNotExist())
                .andExpect(jsonPath("$.data.lowSourcePrice").doesNotExist())
                .andExpect(jsonPath("$.data.spread").doesNotExist())
                .andExpect(jsonPath("$.data.spreadPercent").doesNotExist());
    }

    @Test
    void spreadNeedsTwoPricesButKeepsTheMeasuredZeroOfTwoEqualPrices() throws Exception {
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(
                Map.of("stdSymbol", "BTC-USDT", "sourcePrices", Map.of("okx", 100)),
                Map.of("stdSymbol", "BTC-USDT", "sourcePrices", Map.of("okx", 100, "binance", 100)));
        mockMvc.perform(get("/api/market/spread").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.highSourcePrice").value(100))
                .andExpect(jsonPath("$.data.spread").doesNotExist())
                .andExpect(jsonPath("$.data.spreadPercent").doesNotExist());
        mockMvc.perform(get("/api/market/spread").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.spread").value(0))
                .andExpect(jsonPath("$.data.spreadPercent").value(0));
    }

    @Test
    void selectedSourcesDoNotInventQualityAndDoNotCountInvalidPricesAsQuotedSources() throws Exception {
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "fusedPrice", 100,
                "sourcePrices", Map.of("okx", 100, "binance", 0, "bybit", "invalid"),
                "confidence", 0.9));
        mockMvc.perform(get("/api/market/price").param("symbol", "BTC-USDT").param("sources", "okx,binance,bybit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confidence").doesNotExist())
                .andExpect(jsonPath("$.data.connectedSourceCount").value(1))
                .andExpect(jsonPath("$.data.sourcePrices.okx").value(100))
                .andExpect(jsonPath("$.data.sourcePrices.binance").doesNotExist())
                .andExpect(jsonPath("$.data.sourcePrices.bybit").doesNotExist());
    }

    @Test
    void getPriceShouldReturnCanonicalSymbolAndNormalizedSource() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT",
                "fusedPrice", new BigDecimal("63000"),
                "timestamp", Instant.parse("2026-04-16T19:30:00Z"),
                "changePercent", new BigDecimal("5.0"),
                "sourcePrices", Map.of("okx", new BigDecimal("62990")),
                "sourceWeights", Map.of("okx", new BigDecimal("1")),
                "sourceEventTimes", Map.of("okx", 1776367740000L),
                "confidence", new BigDecimal("0.98")));

        mockMvc.perform(get("/api/market/price")
                        .param("symbol", "btcusdt")
                        .param("source", "mystery"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.source").value("fused"))
                .andExpect(jsonPath("$.data.timestamp").value("2026-04-16T19:30:00Z"))
                .andExpect(jsonPath("$.data.sourcePrices.okx").value(62990))
                .andExpect(jsonPath("$.data.sourceEventTimes.okx").value(1776367740000L))
                .andExpect(jsonPath("$.data.confidence").value(0.98));

        verify(marketDataService, org.mockito.Mockito.never()).getRealtimePrice(any(), any());
        verify(marketDataService).getFusedTicker("btcusdt");
    }

    @Test
    void getPriceKeepsUnknownTimestampWithoutInventingReadTime() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "fusedPrice", new BigDecimal("63000")));

        mockMvc.perform(get("/api/market/price").param("symbol", "btcusdt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(63000))
                .andExpect(jsonPath("$.data.quoteOrigin").value("UNKNOWN"))
                .andExpect(jsonPath("$.data.timestamp").doesNotExist());
    }

    @Test
    void getPricePassesOnTheFusionThresholdsAndLeavesThemOutWhenTheSnapshotHasNone() throws Exception {
        // FR-25：融合快照带的阈值要到达前端读的 /market/price
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "fusedPrice", new BigDecimal("63000"),
                "thresholds", Map.of("exclusionTrust", new BigDecimal("0.2"), "deviationSigma", new BigDecimal("3.0"))));
        mockMvc.perform(get("/api/market/price").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.thresholds.exclusionTrust").value(0.2))
                .andExpect(jsonPath("$.data.thresholds.deviationSigma").value(3.0));

        when(marketDataService.getFusedTicker("ETH-USDT")).thenReturn(Map.of(
                "stdSymbol", "ETH-USDT", "fusedPrice", new BigDecimal("3000")));
        mockMvc.perform(get("/api/market/price").param("symbol", "ETH-USDT"))
                .andExpect(jsonPath("$.data.thresholds").doesNotExist());
    }

    @Test
    void historicalFallbackDisclosesOriginWithoutInventingConfidence() throws Exception {
        when(marketDataService.getFusedTicker("BTC-USDT")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT", "fusedPrice", new BigDecimal("100"),
                "quoteOrigin", MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE,
                "timestamp", Instant.parse("2026-04-16T19:30:00Z")));
        mockMvc.perform(get("/api/market/price").param("symbol", "BTC-USDT").param("sources", "okx"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quoteOrigin").value("HISTORICAL_KLINE"))
                .andExpect(jsonPath("$.data.timestamp").value("2026-04-16T19:30:00Z"))
                .andExpect(jsonPath("$.data.confidence").doesNotExist());
    }

    @Test
    void getPriceShouldAlsoServeUnversionedMarketFacade() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT",
                "fusedPrice", new BigDecimal("63000"),
                "timestamp", Instant.parse("2026-04-16T19:30:00Z"),
                "changePercent", new BigDecimal("5.0"),
                "sourcePrices", Map.of("okx", new BigDecimal("62990")),
                "sourceWeights", Map.of("okx", new BigDecimal("1")),
                "confidence", new BigDecimal("0.98")));

        mockMvc.perform(get("/api/market/price")
                        .param("symbol", "btcusdt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.source").value("fused"))
                .andExpect(jsonPath("$.data.timestamp").value("2026-04-16T19:30:00Z"))
                .andExpect(jsonPath("$.data.sourcePrices.okx").value(62990));
    }

    @Test
    void getPriceShouldRecomputeConfidenceForSelectedSources() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "sourceRollingTrust", Map.of("okx", Map.of("status", "STALE", "effectiveFactor", 1),
                        "bybit", Map.of("status", "CURRENT", "score", 0.9)),
                "sourceTrust", Map.of("okx", BigDecimal.ONE, "bybit", new BigDecimal("0.9")),
                "stdSymbol", "BTC-USDT",
                "fusedPrice", new BigDecimal("63000"),
                "timestamp", Instant.parse("2026-04-16T19:30:00Z"),
                "changePercent", new BigDecimal("5.0"),
                "sourcePrices", Map.of(
                        "okx", new BigDecimal("62990"),
                        "binance", new BigDecimal("63010"),
                        "bybit", new BigDecimal("70000")),
                "sourceWeights", Map.of(
                        "okx", new BigDecimal("1.0"),
                        "binance", new BigDecimal("0.8"),
                        "bybit", new BigDecimal("0.5")),
                "sourceDq", Map.of(
                        "okx", new BigDecimal("1.0"),
                        "binance", new BigDecimal("0.8"),
                        "bybit", new BigDecimal("0.5")),
                "confidence", new BigDecimal("0.98")));

        // 选中 okx+binance（均连通）→ avgDq=(1.0+0.8)/2=0.9, coverage=2/2=1.0 → confidence=0.9
        mockMvc.perform(get("/api/market/price")
                        .param("symbol", "btcusdt")
                        .param("sources", "okx,binance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confidence").value(0.9))
                .andExpect(jsonPath("$.data.sourceRollingTrust.okx.status").value("STALE"))
                .andExpect(jsonPath("$.data.sourceRollingTrust.okx.score").doesNotExist())
                .andExpect(jsonPath("$.data.sourceRollingTrust.bybit").doesNotExist())
                .andExpect(jsonPath("$.data.sourceTrust.okx").value(1))
                .andExpect(jsonPath("$.data.sourceTrust.bybit").doesNotExist())
                .andExpect(jsonPath("$.data.sourcePrices.okx").value(62990))
                .andExpect(jsonPath("$.data.sourcePrices.binance").value(63010))
                .andExpect(jsonPath("$.data.sourcePrices.bybit").doesNotExist())
                .andExpect(jsonPath("$.data.connectedSourceCount").value(2))
                .andExpect(jsonPath("$.data.sourceCoverage").value(1.0));
    }

    @Test
    void getPriceShouldLowerConfidenceWhenSelectedSourceMissing() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT",
                "fusedPrice", new BigDecimal("63000"),
                "timestamp", Instant.parse("2026-04-16T19:30:00Z"),
                "changePercent", new BigDecimal("5.0"),
                "sourcePrices", Map.of("okx", new BigDecimal("62990")),
                "sourceWeights", Map.of("okx", new BigDecimal("1.0")),
                "sourceDq", Map.of("okx", new BigDecimal("1.0")),
                "confidence", new BigDecimal("0.98")));

        // 选中 okx+binance，但 binance 无报价（失联）→ 1 连通 / 2 所选，avgDq=1.0, coverage=0.5 → confidence=0.5
        mockMvc.perform(get("/api/market/price")
                        .param("symbol", "btcusdt")
                        .param("sources", "okx,binance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confidence").value(0.5))
                .andExpect(jsonPath("$.data.connectedSourceCount").value(1))
                .andExpect(jsonPath("$.data.sourceCoverage").value(0.5));
    }

    @Test
    void getPriceShouldReturnHttp404WhenSymbolMissing() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of());

        mockMvc.perform(get("/api/market/price")
                        .param("symbol", "btcusdt"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001))
                .andExpect(jsonPath("$.message").value("price not found for symbol: btcusdt"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"unsupported", "okx", "binance"})
    void getKlineShouldRejectSourcesItCannotServe(String source) throws Exception {
        // N-14：K 线只有融合口径；此前 source 被忽略，okx 还会原样回显，读者以为拿到的是单所 K 线
        mockMvc.perform(get("/api/market/kline")
                        .param("symbol", "BTCUSDT")
                        .param("source", source)
                        .param("interval", "1m"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("fused")));
        verify(marketDataService, org.mockito.Mockito.never()).getKlineData(any());
    }

    @Test
    void getKlineShouldNormalizeSourceInResponse() throws Exception {
        when(marketDataService.getKlineData(any())).thenReturn(MarketDataDTO.KlineResponse.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .count(1)
                .data(java.util.List.of(MarketDataDTO.KlineData.builder()
                        .openTime(Instant.parse("2026-04-16T19:00:00Z"))
                        .open("60000")
                        .high("61000")
                        .low("59900")
                        .close("60500")
                        .volume("100")
                        .quoteVolume("6050000")
                        .trades(10)
                        .build()))
                .build());

        mockMvc.perform(get("/api/market/kline")
                        .param("symbol", "BTCUSDT")
                        .param("source", "FUSED")
                        .param("interval", "1m"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.source").value("fused"))
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.data[0].openTime").value("2026-04-16T19:00:00Z"));
    }

    @Test
    void getKlineShouldAlsoServeUnversionedMarketFacadeWithOneMinuteDefault() throws Exception {
        when(marketDataService.getKlineData(any())).thenReturn(MarketDataDTO.KlineResponse.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .count(0)
                .data(java.util.List.of())
                .build());

        mockMvc.perform(get("/api/market/kline")
                        .param("symbol", "BTCUSDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.interval").value("1m"))
                .andExpect(jsonPath("$.data.source").value("fused"));

        verify(marketDataService).getKlineData(org.mockito.ArgumentMatchers.argThat(request ->
                "BTCUSDT".equals(request.getSymbol())
                        && "1m".equals(request.getInterval())
                        && Integer.valueOf(100).equals(request.getLimit())));
    }

    @Test
    void listShouldAlsoServeUnversionedMarketFacade() throws Exception {
        when(marketDataService.getMarketDataList()).thenReturn(java.util.List.of(MarketDataDTO.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("63000"))
                .build()));

        mockMvc.perform(get("/api/market/list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].symbol").value("BTC-USDT"));
    }

    @Test
    void getSpreadShouldReturnCanonicalSymbolFromFusedPayload() throws Exception {
        when(marketDataService.getFusedTicker("ethusdt")).thenReturn(Map.of(
                "stdSymbol", "ETH-USDT",
                "sourcePrices", Map.of(
                        "okx", new BigDecimal("3050"),
                        "binance", new BigDecimal("3040")),
                "timestamp", "2026-04-16T19:35:00"));

        mockMvc.perform(get("/api/market/spread")
                        .param("symbol", "ethusdt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("ETH-USDT"))
                .andExpect(jsonPath("$.data.highSourcePrice").value(3050))
                .andExpect(jsonPath("$.data.lowSourcePrice").value(3040))
                .andExpect(jsonPath("$.data.spread").value(10));

        verify(marketDataService).getFusedTicker("ethusdt");
    }

    @Test
    void getSpreadShouldRespectSelectedSources() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT",
                "sourcePrices", Map.of(
                        "okx", new BigDecimal("100"),
                        "binance", new BigDecimal("102"),
                        "bybit", new BigDecimal("500")),
                "timestamp", "2026-04-16T19:35:00Z"));

        mockMvc.perform(get("/api/market/spread")
                        .param("symbol", "btcusdt")
                        .param("sources", "okx,binance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.selectedSources[0]").value("okx"))
                .andExpect(jsonPath("$.data.selectedSources[1]").value("binance"))
                .andExpect(jsonPath("$.data.connectedSourceCount").value(2))
                .andExpect(jsonPath("$.data.sourceCoverage").value(1.0))
                .andExpect(jsonPath("$.data.highSourcePrice").value(102))
                .andExpect(jsonPath("$.data.lowSourcePrice").value(100))
                .andExpect(jsonPath("$.data.sourcePrices.bybit").doesNotExist());
    }

    @Test
    void getSpreadShouldAlsoServeUnversionedMarketFacade() throws Exception {
        when(marketDataService.getFusedTicker("btcusdt")).thenReturn(Map.of(
                "stdSymbol", "BTC-USDT",
                "sourcePrices", Map.of(
                        "okx", new BigDecimal("100"),
                        "binance", new BigDecimal("102")),
                "timestamp", "2026-04-16T19:35:00Z"));

        mockMvc.perform(get("/api/market/spread")
                        .param("symbol", "btcusdt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.highSourcePrice").value(102))
                .andExpect(jsonPath("$.data.lowSourcePrice").value(100));
    }

    @Test
    void getSpreadShouldReturnHttp404WhenNoFusedTickerExists() throws Exception {
        when(marketDataService.getFusedTicker("ethusdt")).thenReturn(Map.of());

        mockMvc.perform(get("/api/market/spread")
                        .param("symbol", "ethusdt"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001))
                .andExpect(jsonPath("$.message").value("market data not found for symbol: ethusdt"));
    }
}
