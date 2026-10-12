package com.crypto.api.service.support;

import com.crypto.api.dto.MarketDataDTO;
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
        when(marketDataService.getRealtimePrice("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(BigDecimal.ONE).quoteOrigin(origin).updateTime(Instant.now()).build());
        assertThatThrownBy(() -> new PaperTradingRealtimeFeedSource(marketDataService)
                .latestBar("BTC-USDT", "1m", null, "MANUAL"))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class);
    }

    @Test
    void tickerFallbackDoesNotInventMissingTime() {
        when(marketDataService.getRealtimePrice("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(BigDecimal.ONE).quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).build());
        assertThatThrownBy(() -> new PaperTradingRealtimeFeedSource(marketDataService)
                .latestBar("BTC-USDT", "1m", null, "MANUAL"))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class);
    }

    @Test
    void tickerFallbackRejectsFutureTime() {
        when(marketDataService.getRealtimePrice("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder().symbol("BTC-USDT")
                        .price(BigDecimal.ONE).quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .updateTime(Instant.now().plusSeconds(3600)).build());
        assertThatThrownBy(() -> new PaperTradingRealtimeFeedSource(marketDataService)
                .latestBar("BTC-USDT", "1m", null, "MANUAL"))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class);
    }

    @Test
    @DisplayName("实时 feed 只读行情服务，从最新 Kline 构造模拟 Bar，不接触交易执行依赖")
    void latestBar_shouldBuildSimulationBarFromReadOnlyKlineSource() {
        PaperTradingRealtimeFeedSource source = new PaperTradingRealtimeFeedSource(marketDataService);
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
                "MACD");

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
        PaperTradingRealtimeFeedSource source = new PaperTradingRealtimeFeedSource(marketDataService);
        Instant priceTime = Instant.parse("2026-06-19T08:44:00Z");
        when(marketDataService.getKlineData(org.mockito.ArgumentMatchers.any()))
                .thenReturn(MarketDataDTO.KlineResponse.builder()
                        .symbol("BTC-USDT")
                        .interval("1m")
                        .data(List.of())
                        .count(0)
                        .build());
        when(marketDataService.getRealtimePrice("BTC-USDT", "fused"))
                .thenReturn(MarketDataDTO.PriceData.builder()
                        .symbol("BTC-USDT")
                        .price(new BigDecimal("63200.00"))
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .updateTime(priceTime)
                        .build());

        PaperTradingBarRequest bar = source.latestBar(
                "BTC-USDT",
                "1m",
                PaperTradingRealtimeFeedRequest.builder().build(),
                "MANUAL");

        assertThat(bar.getTimestamp()).isEqualTo(priceTime.toEpochMilli());
        assertThat(bar.getOpen()).isEqualByComparingTo("63200.00");
        assertThat(bar.getClose()).isEqualByComparingTo("63200.00");
        assertThat(bar.getSignal()).isEqualTo("HOLD");
        assertThat(bar.getFeedMode()).isEqualTo("REALTIME");
        assertThat(bar.getDataSource()).isEqualTo("FUSED_TICKER");
        assertThat(bar.getSignalSource()).isEqualTo("SYSTEM");
        assertThat(bar.getSignalLabel()).isEqualTo("SYSTEM HOLD");
    }
}
