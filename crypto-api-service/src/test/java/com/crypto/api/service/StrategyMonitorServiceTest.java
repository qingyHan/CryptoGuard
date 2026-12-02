package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.common.market.QuoteAvailability;
import java.time.Instant;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

class StrategyMonitorServiceTest {

    private final ScheduledJobCoordinator scheduledJobCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };
    private final MarketDataService marketDataService = mock(MarketDataService.class);
    private final SymbolConfigService symbolConfigService = mock(SymbolConfigService.class);

    @Test
    void getStrategySymbolsShouldMatchNormalizedDashedSymbols() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDC").build()));
        StrategyMonitorService service = newService(mockRedisTemplate());

        StrategyConfig strategy = StrategyConfig.builder()
                .id(1L)
                .symbols("btc_usdt, ,ETH-USDT, ethusdc, ETH/USDC")
                .build();

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT", "ETH-USDC"), service.getStrategySymbols(strategy));
    }

    @Test
    void getStrategySymbolsShouldReturnEmptyListWhenConfiguredSymbolsAreUnsupported() {
        StrategyMonitorService service = newService(mockRedisTemplate());

        StrategyConfig strategy = StrategyConfig.builder()
                .id(2L)
                .symbols("LINK-USDT")
                .build();

        Assertions.assertTrue(service.getStrategySymbols(strategy).isEmpty());
    }

    @Test
    void getStrategySymbolsShouldReturnAllSupportedSymbolsForWildcard() {
        StrategyMonitorService service = newService(mockRedisTemplate());

        StrategyConfig strategy = StrategyConfig.builder()
                .id(3L)
                .symbols("*")
                .build();

        Assertions.assertEquals(
                List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT", "XRP-USDT", "ADA-USDT", "DOGE-USDT"),
                service.getStrategySymbols(strategy));
    }

    @Test
    void fetchCurrentPricesRequiresQualifiedMarketSnapshotRatherThanBareRedisPrice() {
        StringRedisTemplate redisTemplate = mockRedisTemplateWithValueOps();
        when(redisTemplate.opsForValue().get("market:price:fused:BTC-USDT")).thenReturn("63000.50");
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("BTC-USDT").price(new BigDecimal("63200"))
                .build());
        StrategyMonitorService service = newService(
                redisTemplate, mock(StrategyService.class), mock(AlertService.class));

        Map<String, BigDecimal> prices = service.fetchCurrentPrices();

        Assertions.assertEquals(0, new BigDecimal("63200").compareTo(prices.get("BTC-USDT")));
        verify(marketDataService).getCurrentQuote("BTC-USDT", "fused");
        verify(redisTemplate.opsForValue(), never()).get("market:price:fused:BTC-USDT");
    }

    @Test
    void strategyMonitoringRejectsHistoricalExpiredAndUnversionedSnapshots() {
        Instant observed = Instant.now().minusSeconds(1);
        StrategyMonitorService service = newService(mockRedisTemplateWithValueOps());
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(
                MarketDataDTO.PriceData.builder().symbol("BTC-USDT").price(new BigDecimal("63000"))
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.HISTORICAL_KLINE)
                        .generatedAt(System.currentTimeMillis())
                        .availability(QuoteAvailability.AVAILABLE).validUntil(Instant.now().plusSeconds(60))
                        .updateTime(Instant.now()).build(),
                MarketDataDTO.PriceData.builder().symbol("BTC-USDT").price(new BigDecimal("63000"))
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .generatedAt(observed.toEpochMilli())
                        .availability(QuoteAvailability.AVAILABLE).validUntil(Instant.now().minusMillis(1))
                        .updateTime(observed).build(),
                MarketDataDTO.PriceData.builder().symbol("BTC-USDT").price(new BigDecimal("63000"))
                        .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                        .availability(QuoteAvailability.AVAILABLE).validUntil(Instant.now().plusSeconds(60))
                        .updateTime(observed).build());
        Assertions.assertTrue(service.fetchCurrentPrices().isEmpty());
        Assertions.assertTrue(service.fetchCurrentPrices().isEmpty());
        Assertions.assertTrue(service.fetchCurrentPrices().isEmpty());
    }

    @Test
    void fetchCurrentPricesShouldUseLocalMarketServiceWhenRedisPriceMissing() {
        StringRedisTemplate redisTemplate = mockRedisTemplateWithValueOps();
        when(marketDataService.getCurrentQuote("ETH-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("ETH-USDT")
                .price(new BigDecimal("3200.25"))
                .build());
        StrategyMonitorService service = newService(redisTemplate);

        Map<String, BigDecimal> prices = service.fetchCurrentPrices();

        Assertions.assertEquals(0, new BigDecimal("3200.25").compareTo(prices.get("ETH-USDT")));
        verify(marketDataService).getCurrentQuote("ETH-USDT", "fused");
    }

    @Test
    void getSupportedSymbolsShouldUseCollectableSymbolConfigWhenAvailable() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("eth_usdt").build()));
        StrategyMonitorService service = newService(mockRedisTemplate());

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getSupportedSymbolsForMonitoring());
    }

    @Test
    void monitorStrategiesShouldTriggerVolumeAnomalyFromKlineVolume() {
        StringRedisTemplate redisTemplate = mockRedisTemplateWithValueOps();
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        StrategyConfig strategy = StrategyConfig.builder()
                .id(10L)
                .strategyName("volume spike")
                .strategyType("VOLUME_ANOMALY")
                .symbols("BTC-USDT")
                .parameters(Map.of("multiplier", 2.0, "baseWindow", 1))
                .tenantId(1L)
                .userId(7L)
                .build();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("BTC-USDT")
                .price(new BigDecimal("65000"))
                .build());
        when(marketDataService.getKlineData(any(MarketDataDTO.KlineQueryRequest.class)))
                .thenReturn(MarketDataDTO.KlineResponse.builder()
                        .symbol("BTC-USDT")
                        .interval("1m")
                        .data(List.of(
                                kline("900", "58500000"),
                                kline("100", "6500000"),
                                kline("200", "13000000"),
                                kline("200", "13000000")))
                        .count(4)
                        .build());
        when(alertService.saveAlert(any(AlertRecord.class))).thenReturn(true);

        StrategyMonitorService service = newService(redisTemplate, strategyService, alertService);
        service.monitorStrategies();

        ArgumentCaptor<AlertRecord> alertCaptor = ArgumentCaptor.forClass(AlertRecord.class);
        verify(alertService).saveAlert(alertCaptor.capture());
        Assertions.assertEquals(AlertType.VOLUME_ANOMALY, alertCaptor.getValue().getAlertType());
        Assertions.assertEquals("BTC-USDT", alertCaptor.getValue().getSymbol());
        verify(strategyService).updateTriggerInfo(10L);
    }

    @Test
    void monitorStrategiesShouldTriggerWhaleTradeFromMinuteQuoteVolume() {
        StringRedisTemplate redisTemplate = mockRedisTemplateWithValueOps();
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        StrategyConfig strategy = StrategyConfig.builder()
                .id(11L)
                .strategyName("large turnover")
                .strategyType("WHALE_TRADE")
                .symbols("ETH-USDT")
                .parameters(Map.of("minAmount", 100000.0))
                .tenantId(1L)
                .userId(8L)
                .build();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("ETH-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("ETH-USDT")
                .price(new BigDecimal("3200"))
                .build());
        when(marketDataService.getKlineData(any(MarketDataDTO.KlineQueryRequest.class)))
                .thenReturn(MarketDataDTO.KlineResponse.builder()
                        .symbol("ETH-USDT")
                        .interval("1m")
                        .data(List.of(kline("100", "320000")))
                        .count(1)
                        .build());
        when(alertService.saveAlert(any(AlertRecord.class))).thenReturn(true);

        StrategyMonitorService service = newService(redisTemplate, strategyService, alertService);
        service.monitorStrategies();

        ArgumentCaptor<AlertRecord> alertCaptor = ArgumentCaptor.forClass(AlertRecord.class);
        verify(alertService).saveAlert(alertCaptor.capture());
        Assertions.assertEquals(AlertType.WHALE_TRADE, alertCaptor.getValue().getAlertType());
        Assertions.assertEquals("ETH-USDT", alertCaptor.getValue().getSymbol());
        verify(strategyService).updateTriggerInfo(11L);
    }

    @Test
    void monitorStrategiesShouldNotRunAStrategyWhoseParametersBreakTheRules() {
        // FR-10：此前越界的 minAmount 被 Math.max(1, x) 改写后照常执行，缺参数时换成默认值执行
        StringRedisTemplate redisTemplate = mockRedisTemplateWithValueOps();
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        StrategyConfig belowRange = StrategyConfig.builder()
                .id(13L).strategyName("legacy tiny whale").strategyType("WHALE_TRADE").symbols("ETH-USDT")
                .parameters(Map.of("minAmount", 100.0)).tenantId(1L).build();
        StrategyConfig missing = StrategyConfig.builder()
                .id(14L).strategyName("legacy no params").strategyType("WHALE_ALERT").symbols("ETH-USDT")
                .parameters(Map.of("threshold", 5)).tenantId(1L).build();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(belowRange, missing));
        when(marketDataService.getCurrentQuote("ETH-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("ETH-USDT")
                .price(new BigDecimal("3200"))
                .build());
        when(marketDataService.getKlineData(any(MarketDataDTO.KlineQueryRequest.class)))
                .thenReturn(MarketDataDTO.KlineResponse.builder()
                        .symbol("ETH-USDT")
                        .interval("1m")
                        .data(List.of(kline("100", "320000")))
                        .count(1)
                        .build());

        StrategyMonitorService service = newService(redisTemplate, strategyService, alertService);
        service.monitorStrategies();

        verify(alertService, never()).saveAlert(any(AlertRecord.class));
    }

    @Test
    void monitorStrategiesShouldSkipBlankStrategyTypeWithoutNoisyFailure() {
        StringRedisTemplate redisTemplate = mockRedisTemplateWithValueOps();
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        StrategyConfig strategy = StrategyConfig.builder()
                .id(12L)
                .strategyName("legacy blank type")
                .symbols("BTC-USDT")
                .parameters(Map.of("threshold", 5))
                .build();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("BTC-USDT")
                .price(new BigDecimal("65000"))
                .build());

        StrategyMonitorService service = newService(redisTemplate, strategyService, alertService);
        service.monitorStrategies();

        verify(alertService, never()).saveAlert(any(AlertRecord.class));
        verify(strategyService, never()).updateTriggerInfo(12L);
    }

    private StringRedisTemplate mockRedisTemplate() {
        return mock();
    }

    private ValueOperations<String, String> mockValueOperations() {
        return mock();
    }

    private StringRedisTemplate mockRedisTemplateWithValueOps() {
        StringRedisTemplate redisTemplate = mockRedisTemplate();
        ValueOperations<String, String> valueOperations = mockValueOperations();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        return redisTemplate;
    }

    @Test
    void aSkippedStrategyIsReportedOnceUntilItsParametersChange() {
        // 审查 R-06：此前每 10 秒对同一个不合规的策略打一条 WARN
        StrategyMonitorService service = newService(mockRedisTemplate());
        StrategyConfig strategy = new StrategyConfig();
        strategy.setId(7L);
        strategy.setStrategyType("PRICE_SPIKE");
        strategy.setParameters(Map.of("threshold", 500, "timeWindow", 60));

        Assertions.assertTrue(service.firstSkipOf(strategy));
        Assertions.assertFalse(service.firstSkipOf(strategy));

        strategy.setParameters(Map.of("threshold", 900, "timeWindow", 60));
        Assertions.assertTrue(service.firstSkipOf(strategy), "参数改动后再报一次");

        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        StrategyService strategyService = mock(StrategyService.class);
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("BTC-USDT").price(new BigDecimal("63200")).build());
        StrategyMonitorService metered = new StrategyMonitorService(
                strategyService, mock(AlertService.class), scheduledJobCoordinator,
                mockRedisTemplateWithValueOps(), marketDataService, symbolConfigService, registry);
        metered.monitorStrategies();
        Assertions.assertEquals(1.0d,
                registry.counter("strategy.monitor.skipped", "reason", "invalid_parameters").count());
    }

    private StrategyMonitorService newService(StringRedisTemplate redisTemplate) {
        return newService(redisTemplate, mock(StrategyService.class), mock(AlertService.class));
    }

    private StrategyMonitorService newService(
            StringRedisTemplate redisTemplate,
            StrategyService strategyService,
            AlertService alertService) {
        return new StrategyMonitorService(
                strategyService,
                alertService,
                scheduledJobCoordinator,
                redisTemplate,
                marketDataService,
                symbolConfigService);
    }

    private MarketDataDTO.KlineData kline(String volume, String quoteVolume) {
        return MarketDataDTO.KlineData.builder()
                .volume(volume)
                .quoteVolume(quoteVolume)
                .build();
    }
}
