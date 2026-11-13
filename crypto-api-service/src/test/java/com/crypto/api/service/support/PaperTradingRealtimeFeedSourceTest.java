package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.api.service.strategy.StrategyLatestSignalParityTest;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.service.MarketDataService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@DisplayName("PaperTradingRealtimeFeedSource")
@ExtendWith(MockitoExtension.class)
class PaperTradingRealtimeFeedSourceTest {

    @Mock
    private MarketDataService marketDataService;

    @ParameterizedTest
    @EnumSource(value = MarketDataDTO.QuoteOrigin.class, names = {"UNKNOWN", "HISTORICAL_KLINE", "SOURCE_SNAPSHOT"})
    void tickerFallbackRejectsUnprovenFusedOrigin(MarketDataDTO.QuoteOrigin origin) {
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(BigDecimal.ONE).quoteOrigin(origin).availability(QuoteAvailability.AVAILABLE)
                        .generatedAt(System.currentTimeMillis()).validUntil(Instant.now().plusSeconds(60))
                        .updateTime(Instant.now()).build());
        assertThatThrownBy(() -> source()
                .latestBar("BTC-USDT", "1m", null, "MANUAL", StrategyLatestSignalParityTest.params("MANUAL")))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class);
    }

    @Test
    void tickerFallbackRejectsExpiredDeadlineDespiteRecentFusedTimestamp() {
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT").price(BigDecimal.ONE)
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                        .generatedAt(Instant.now().minusSeconds(1).toEpochMilli())
                        .updateTime(Instant.now().minusSeconds(1)).validUntil(Instant.now().minusMillis(1)).build());
        assertThatThrownBy(() -> source()
                .latestBar("BTC-USDT", "1m", null, "MANUAL", StrategyLatestSignalParityTest.params("MANUAL")))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class);
    }

    @Test
    void tickerFallbackDoesNotInventMissingTimeOrGeneration() {
        Instant observed = Instant.now().minusSeconds(1);
        for (boolean missingTime : List.of(true, false)) {
            when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                    .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                            .price(BigDecimal.ONE).quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                            .generatedAt(missingTime ? observed.toEpochMilli() : null)
                            .updateTime(missingTime ? null : observed)
                            .availability(QuoteAvailability.AVAILABLE)
                            .validUntil(observed.plusSeconds(60)).build());
            assertThatThrownBy(() -> source()
                    .latestBar("BTC-USDT", "1m", null, "MANUAL", StrategyLatestSignalParityTest.params("MANUAL")))
                    .isInstanceOf(com.crypto.api.exception.BusinessException.class);
        }
    }

    @Test
    void tickerFallbackRejectsFutureTime() {
        Instant futureTime = Instant.now().plusSeconds(3600);
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(BigDecimal.ONE).quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .availability(QuoteAvailability.AVAILABLE).generatedAt(System.currentTimeMillis())
                        .validUntil(futureTime.plusSeconds(60)).updateTime(futureTime).build());
        assertThatThrownBy(() -> source()
                .latestBar("BTC-USDT", "1m", null, "MANUAL", StrategyLatestSignalParityTest.params("MANUAL")))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class);
    }

    @Test
    @DisplayName("实时 feed 只读行情服务，从最新 Kline 构造模拟 Bar；MANUAL 账户沿用请求中的人工信号")
    void latestBar_shouldBuildSimulationBarFromReadOnlyKlineSource() {
        PaperTradingRealtimeFeedSource source = source();
        Instant barTime = Instant.parse("2026-06-19T08:43:00Z");
        when(marketDataService.getKlineData(org.mockito.ArgumentMatchers.any()))
                .thenReturn(MarketDataDTO.KlineResponse.builder()
                        .symbol("BTC-USDT")
                        .interval("1m")
                        .data(List.of(MarketDataDTO.KlineData.builder()
                                .openTime(barTime)
                                .open("63000.00")
                                .close("63120.50")
                                .build()))
                        .count(1)
                        .build());

        PaperTradingBarRequest bar = source.latestBar(
                "BTC-USDT",
                "1m",
                PaperTradingRealtimeFeedRequest.builder()
                        .signal("BUY")
                        .signalSource("MODEL")
                        .build(),
                "MANUAL",
                StrategyLatestSignalParityTest.params("MANUAL"));

        assertThat(bar.getTimestamp()).isEqualTo(barTime.toEpochMilli());
        assertThat(bar.getOpen()).isEqualByComparingTo("63000.00");
        assertThat(bar.getClose()).isEqualByComparingTo("63120.50");
        assertThat(bar.getSignal()).isEqualTo("BUY");
        assertThat(bar.getFeedMode()).isEqualTo("REALTIME");
        assertThat(bar.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(bar.getSignalSource()).isEqualTo("MODEL");
        assertThat(bar.getSignalLabel()).isEqualTo("MODEL BUY");
        assertThat(bar.getDataFreshnessMs()).isGreaterThanOrEqualTo(0L);

        ArgumentCaptor<MarketDataDTO.KlineQueryRequest> requestCaptor =
                ArgumentCaptor.forClass(MarketDataDTO.KlineQueryRequest.class);
        verify(marketDataService).getKlineData(requestCaptor.capture());
        assertThat(requestCaptor.getValue().getSymbol()).isEqualTo("BTC-USDT");
        assertThat(requestCaptor.getValue().getInterval()).isEqualTo("1m");
        assertThat(requestCaptor.getValue().getLimit()).isEqualTo(1);
        verifyNoMoreInteractions(marketDataService);
    }

    @Test
    @DisplayName("无 Kline 时降级读取 fused ticker，仍只生成 HOLD 模拟 Bar")
    void latestBar_shouldFallbackToFusedTickerWhenKlineIsMissing() {
        PaperTradingRealtimeFeedSource source = source();
        Instant priceTime = Instant.now().minusSeconds(1);
        when(marketDataService.getKlineData(org.mockito.ArgumentMatchers.any()))
                .thenReturn(MarketDataDTO.KlineResponse.builder()
                        .symbol("BTC-USDT")
                        .interval("1m")
                        .data(List.of())
                        .count(0)
                        .build());
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder()
                        .symbol("BTC-USDT")
                        .price(new BigDecimal("63200.00"))
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .availability(QuoteAvailability.AVAILABLE).validUntil(Instant.now().plusSeconds(60))
                        .generatedAt(System.currentTimeMillis())
                        .updateTime(priceTime)
                        .build());

        PaperTradingBarRequest bar = source.latestBar(
                "BTC-USDT",
                "1m",
                PaperTradingRealtimeFeedRequest.builder().build(),
                "MANUAL",
                StrategyLatestSignalParityTest.params("MANUAL"));

        assertThat(bar.getTimestamp()).isEqualTo(priceTime.toEpochMilli());
        assertThat(bar.getOpen()).isEqualByComparingTo("63200.00");
        assertThat(bar.getClose()).isEqualByComparingTo("63200.00");
        assertThat(bar.getSignal()).isEqualTo("HOLD");
        assertThat(bar.getFeedMode()).isEqualTo("REALTIME");
        assertThat(bar.getDataSource()).isEqualTo("FUSED_TICKER");
        assertThat(bar.getSignalSource()).isEqualTo("SYSTEM");
        assertThat(bar.getSignalLabel()).isEqualTo("SYSTEM HOLD");
    }

    private PaperTradingRealtimeFeedSource source() {
        return new PaperTradingRealtimeFeedSource(marketDataService, StrategyLatestSignalParityTest.registry());
    }

    /** 以 DTO 形式返回 K 线，且按时间倒序，验证来源内部按时间升序重排。 */
    private void klinesAnswer(List<KlineData> klines) {
        List<MarketDataDTO.KlineData> rows = new java.util.ArrayList<>();
        for (KlineData kline : klines) {
            rows.add(0, MarketDataDTO.KlineData.builder()
                    .openTime(DateTimeUtil.utcDateTimeToInstant(kline.getOpenTime()))
                    .open(kline.getOpen().toPlainString())
                    .high(kline.getHigh().toPlainString())
                    .low(kline.getLow().toPlainString())
                    .close(kline.getClose().toPlainString())
                    .volume(kline.getVolume().toPlainString())
                    .build());
        }
        when(marketDataService.getKlineData(org.mockito.ArgumentMatchers.any()))
                .thenReturn(MarketDataDTO.KlineResponse.builder().symbol("BTC-USDT").interval("1m")
                        .data(rows).count(rows.size()).build());
    }

    @Test
    @DisplayName("FR-18 策略账户：按账户策略在最近 K 线上计算信号（与回测同一实现），忽略请求里的信号")
    void strategyAccountComputesItsOwnSignal() {
        List<KlineData> klines = StrategyLatestSignalParityTest.series(300);
        klinesAnswer(klines);
        BacktestParams params = StrategyLatestSignalParityTest.params("MACD");
        com.crypto.api.service.strategy.AbstractTradingStrategy.SignalResult expected =
                StrategyLatestSignalParityTest.registry().resolve("MACD").latestSignal(klines, params);

        PaperTradingBarRequest bar = source().latestBar("BTC-USDT", "1m",
                PaperTradingRealtimeFeedRequest.builder().signal("SELL").signalSource("MODEL").build(),
                "MACD", params);

        assertThat(bar.getSignal()).isEqualTo(expected.signal());
        assertThat(bar.getSignalLabel()).isEqualTo(expected.label());
        assertThat(bar.getSignalSource()).isEqualTo("STRATEGY");
        assertThat(bar.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(bar.getTimestamp()).isEqualTo(
                DateTimeUtil.utcDateTimeToInstant(klines.get(klines.size() - 1).getOpenTime()).toEpochMilli());
        ArgumentCaptor<MarketDataDTO.KlineQueryRequest> captor =
                ArgumentCaptor.forClass(MarketDataDTO.KlineQueryRequest.class);
        verify(marketDataService).getKlineData(captor.capture());
        assertThat(captor.getValue().getLimit()).isEqualTo(PaperTradingRealtimeFeedSource.STRATEGY_WINDOW_BARS);
    }

    @Test
    @DisplayName("FR-18 策略账户历史不足：本 Bar 观望，信号来源明确标为 STRATEGY_UNAVAILABLE")
    void strategyAccountWithTooLittleHistorySaysSo() {
        klinesAnswer(StrategyLatestSignalParityTest.series(10));

        PaperTradingBarRequest bar = source().latestBar("BTC-USDT", "1m", null, "MACD",
                StrategyLatestSignalParityTest.params("MACD"));

        assertThat(bar.getSignal()).isEqualTo("HOLD");
        assertThat(bar.getSignalSource()).isEqualTo("STRATEGY_UNAVAILABLE");
        assertThat(bar.getSignalLabel()).contains("35").contains("10");
    }

    @Test
    @DisplayName("FR-18 策略账户无 K 线、退到融合 tick：没有 K 线就算不了策略，标为 STRATEGY_UNAVAILABLE")
    void strategyAccountOnTickerFallbackSaysSignalUnavailable() {
        klinesAnswer(List.of());
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(new BigDecimal("63200.00"))
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .availability(QuoteAvailability.AVAILABLE).validUntil(Instant.now().plusSeconds(60))
                        .generatedAt(System.currentTimeMillis())
                        .updateTime(Instant.now().minusSeconds(1)).build());

        PaperTradingBarRequest bar = source().latestBar("BTC-USDT", "1m",
                PaperTradingRealtimeFeedRequest.builder().signal("BUY").build(), "RSI",
                StrategyLatestSignalParityTest.params("RSI"));

        assertThat(bar.getSignal()).isEqualTo("HOLD");
        assertThat(bar.getSignalSource()).isEqualTo("STRATEGY_UNAVAILABLE");
        assertThat(bar.getDataSource()).isEqualTo("FUSED_TICKER");
    }

    @Test
    @DisplayName("FR-18 未知策略类型的旧账户：不当作人工账户收下请求信号")
    void unknownStrategyTypeIsUnavailableNotManual() {
        klinesAnswer(StrategyLatestSignalParityTest.series(50));

        PaperTradingBarRequest bar = source().latestBar("BTC-USDT", "1m",
                PaperTradingRealtimeFeedRequest.builder().signal("BUY").build(), "LEGACY_X",
                StrategyLatestSignalParityTest.params("LEGACY_X"));

        assertThat(bar.getSignal()).isEqualTo("HOLD");
        assertThat(bar.getSignalSource()).isEqualTo("STRATEGY_UNAVAILABLE");
    }

    @Test
    @DisplayName("FR-18 支持的策略：MANUAL 与注册表中的类型")
    void supportsManualAndRegisteredStrategies() {
        PaperTradingRealtimeFeedSource source = source();
        assertThat(source.supportsStrategy("MANUAL")).isTrue();
        assertThat(source.supportsStrategy("macd")).isTrue();
        assertThat(source.supportsStrategy("KDJ")).isTrue();
        assertThat(source.supportsStrategy("LEGACY_X")).isFalse();
        assertThat(source.supportsStrategy(null)).isFalse();
    }
}
