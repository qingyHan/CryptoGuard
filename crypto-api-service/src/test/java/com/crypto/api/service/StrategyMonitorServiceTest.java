package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.port.outbound.MarketDataQueryPort.QuoteStoreUnavailableException;
import com.crypto.api.service.StrategyEvaluationObservations.Reason;
import com.crypto.api.service.StrategyEvaluationObservations.Status;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.crypto.common.market.QuoteAvailability;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StrategyMonitorServiceTest {

    private final ScheduledJobCoordinator scheduledJobCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };
    private final MarketDataService marketDataService = mock(MarketDataService.class);
    private final SymbolConfigService symbolConfigService = mock(SymbolConfigService.class);
    private final StrategyEvaluationObservations observations = new StrategyEvaluationObservations();

    @BeforeEach
    void configureCollectableSymbols() {
        setCollectableSymbols("BTC-USDT", "ETH-USDT", "BNB-USDT");
    }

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

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT", "ETH-USDC"),
                List.copyOf(StrategyMonitorService.requestedSymbols(strategy, service.getSupportedSymbolsForMonitoring())));
    }

    @Test
    void requestedSymbolsShouldPreserveUnsupportedTargetsForReporting() {
        StrategyMonitorService service = newService(mockRedisTemplate());

        StrategyConfig strategy = StrategyConfig.builder()
                .id(2L)
                .symbols("LINK-USDT")
                .build();

        Assertions.assertEquals(List.of("LINK-USDT"),
                List.copyOf(StrategyMonitorService.requestedSymbols(strategy, service.getSupportedSymbolsForMonitoring())));
    }

    @Test
    void getStrategySymbolsShouldReturnAllSupportedSymbolsForWildcard() {
        StrategyMonitorService service = newService(mockRedisTemplate());

        StrategyConfig strategy = StrategyConfig.builder()
                .id(3L)
                .symbols("*")
                .build();

        Assertions.assertEquals(
                List.of("BTC-USDT", "ETH-USDT", "BNB-USDT"),
                StrategyMonitorService.requestedSymbols(strategy, service.getSupportedSymbolsForMonitoring()));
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

        Map<String, BigDecimal> prices = service.fetchCurrentPrices(service.getSupportedSymbolsForMonitoring()).prices();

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
        Assertions.assertTrue(service.fetchCurrentPrices(List.of("BTC-USDT")).prices().isEmpty());
        Assertions.assertTrue(service.fetchCurrentPrices(List.of("BTC-USDT")).prices().isEmpty());
        Assertions.assertTrue(service.fetchCurrentPrices(List.of("BTC-USDT")).prices().isEmpty());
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

        Map<String, BigDecimal> prices = service.fetchCurrentPrices(service.getSupportedSymbolsForMonitoring()).prices();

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

    @Test
    void distinguishesRoundWideQuoteAbsenceFromMixedTargetsAndQuoteFailure() {
        StrategyConfig strategy = whaleStrategy("BTC-USDT,ETH-USDT,LINK-USDT");
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        StrategyMonitorService service = new StrategyMonitorService(strategyService, alertService,
                scheduledJobCoordinator, mockRedisTemplateWithValueOps(), marketDataService, symbolConfigService,
                observations, registry);

        service.monitorStrategies();

        var unavailable = observations.latestFor(strategy);
        Assertions.assertEquals(Status.NOT_EVALUATED, unavailable.status());
        Assertions.assertEquals(3, unavailable.targetCount());
        Assertions.assertEquals(0, unavailable.evaluatedTargetCount());
        Assertions.assertEquals(Map.of(Reason.MISSING_QUOTE, 2, Reason.TARGET_NOT_COLLECTED, 1), unavailable.reasons());
        Assertions.assertEquals(1, registry.counter("strategy.monitor.skipped", "reason", "no_current_prices").count());
        Assertions.assertNull(registry.find("strategy.monitor.skipped").tag("reason", "missing_symbol_price").counter());
        verify(marketDataService, never()).getKlineData(any());

        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(fusedQuote(Instant.now(), "100"));
        when(marketDataService.getCurrentQuote("ETH-USDT", "fused")).thenThrow(new QuoteStoreUnavailableException(null));
        when(marketDataService.getKlineData(any())).thenReturn(minuteKlines(kline("0", "0")));
        service.monitorStrategies();

        var mixed = observations.latestFor(strategy);
        Assertions.assertEquals(Status.PARTIALLY_EVALUATED, mixed.status());
        Assertions.assertEquals(3, mixed.targetCount());
        Assertions.assertEquals(1, mixed.evaluatedTargetCount());
        Assertions.assertEquals(Map.of(Reason.QUOTE_STORE_UNAVAILABLE, 1, Reason.TARGET_NOT_COLLECTED, 1), mixed.reasons());
        Assertions.assertEquals(1, registry.counter("strategy.monitor.skipped", "reason", "quote_store_unavailable").count());
        verify(marketDataService, never()).getCurrentQuote("LINK-USDT", "fused");
        verifyNoInteractions(alertService);
    }

    @Test
    void distinguishesKlineQueryFailureFromMissingSamplesAndContinuesOtherTargets() {
        StrategyConfig strategy = whaleStrategy("*");
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote(anyString(), org.mockito.ArgumentMatchers.eq("fused")))
                .thenReturn(fusedQuote(Instant.now(), "100"));
        when(marketDataService.getKlineData(any())).thenAnswer(call -> {
            MarketDataDTO.KlineQueryRequest query = call.getArgument(0);
            return switch (query.getSymbol()) {
                case "BTC-USDT" -> throw new IllegalStateException("simulated kline read failure");
                case "ETH-USDT" -> minuteKlines();
                default -> minuteKlines(kline("1", "100"));
            };
        });
        StrategyMonitorService service = newService(mockRedisTemplateWithValueOps(), strategyService, alertService);

        service.monitorStrategies();

        var partial = observations.latestFor(strategy);
        Assertions.assertEquals(Status.PARTIALLY_EVALUATED, partial.status());
        Assertions.assertEquals(1, partial.evaluatedTargetCount());
        Assertions.assertEquals(Map.of(Reason.KLINE_QUERY_FAILED, 1, Reason.KLINE_INSUFFICIENT, 1), partial.reasons());
        verify(marketDataService).getKlineData(argThat(query -> query.getSymbol().equals("BNB-USDT")));

        org.mockito.Mockito.doReturn(minuteKlines(kline("1", "100"))).when(marketDataService).getKlineData(any());
        service.monitorStrategies();

        var recovered = observations.latestFor(strategy);
        Assertions.assertEquals(Status.EVALUATED, recovered.status());
        Assertions.assertEquals(3, recovered.evaluatedTargetCount());
        Assertions.assertTrue(recovered.reasons().isEmpty());
        verifyNoInteractions(alertService);
    }

    @Test
    void confirmedEmptyCollectableListDoesNotFallBackToDefaultSymbols() {
        setCollectableSymbols();
        StrategyConfig wildcard = whaleStrategy("*");
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(wildcard));
        StrategyMonitorService service = newService(mockRedisTemplateWithValueOps(), strategyService, alertService);

        service.monitorStrategies();

        var observation = observations.latestFor(wildcard);
        Assertions.assertEquals(Status.NOT_EVALUATED, observation.status());
        Assertions.assertEquals(0, observation.targetCount());
        Assertions.assertEquals(Map.of(Reason.TARGET_NOT_COLLECTED, 1), observation.reasons());
        verifyNoInteractions(marketDataService, alertService);
    }

    @Test
    void priceWindowWaitsForHistoricalCoverageAndCooldownDoesNotSaveAnotherAlert() {
        setCollectableSymbols("BTC-USDT");
        Instant[] now = {Instant.parse("2026-04-16T12:00:00Z")};
        var observed = observationsAt(now);
        StrategyConfig strategy = priceStrategy(1);
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        StringRedisTemplate redis = mockRedisTemplateWithValueOps();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenAnswer(call -> fusedQuote(now[0], "100"))
                .thenAnswer(call -> fusedQuote(now[0], "110"))
                .thenAnswer(call -> fusedQuote(now[0], "110"));
        StrategyMonitorService service = new StrategyMonitorService(strategyService, alertService,
                scheduledJobCoordinator, redis, marketDataService, symbolConfigService, observed, registry);

        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.PRICE_HISTORY_WARMUP, 1), observed.latestFor(strategy).reasons());
        now[0] = now[0].plusSeconds(10);
        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.PRICE_HISTORY_WARMUP, 1), observed.latestFor(strategy).reasons());
        verifyNoInteractions(alertService);

        now[0] = now[0].plusSeconds(50);
        var cooldownValues = redis.opsForValue();
        when(redis.hasKey(anyString())).thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.EVALUATION_FAILED, 1), observed.latestFor(strategy).reasons());
        verify(cooldownValues, never()).setIfAbsent(anyString(), anyString(), eq(StrategyTriggers.COOLDOWN));
        verifyNoInteractions(alertService);

        doReturn(false).when(redis).hasKey(anyString());
        when(cooldownValues.setIfAbsent(anyString(), eq("1"), eq(StrategyTriggers.COOLDOWN)))
                .thenReturn(false)
                .thenReturn(null)
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"))
                .thenReturn(true);
        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.COOLDOWN, 1), observed.latestFor(strategy).reasons());
        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.EVALUATION_FAILED, 1), observed.latestFor(strategy).reasons());
        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.EVALUATION_FAILED, 1), observed.latestFor(strategy).reasons());
        verifyNoInteractions(alertService);

        service.monitorStrategies();
        Assertions.assertEquals(Status.EVALUATED, observed.latestFor(strategy).status());
        ArgumentCaptor<AlertRecord> alert = ArgumentCaptor.forClass(AlertRecord.class);
        verify(alertService).saveAlert(alert.capture());
        Assertions.assertEquals(AlertType.PRICE_SPIKE, alert.getValue().getAlertType());

        when(redis.hasKey(anyString())).thenReturn(true);
        now[0] = now[0].plusSeconds(10);
        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.COOLDOWN, 1), observed.latestFor(strategy).reasons());
        verify(alertService, times(1)).saveAlert(any(AlertRecord.class));
        double failures = registry.counter("strategy.monitor.skipped", "reason", "evaluation_failed").count();
        Assertions.assertEquals(3.0, failures);
    }

    @Test
    void aConfiguredLongPriceWindowRetainsAUsableHistoricalSample() {
        setCollectableSymbols("BTC-USDT");
        Instant[] now = {Instant.parse("2026-04-16T12:00:00Z")};
        var observed = observationsAt(now);
        StrategyConfig strategy = priceStrategy(1440);
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused"))
                .thenAnswer(call -> fusedQuote(now[0], "100"))
                .thenAnswer(call -> fusedQuote(now[0], "110"));
        StrategyMonitorService service = new StrategyMonitorService(strategyService, alertService,
                scheduledJobCoordinator, mockRedisTemplateWithValueOps(), marketDataService, symbolConfigService,
                observed, (SimpleMeterRegistry) null);

        service.monitorStrategies();
        Assertions.assertEquals(Map.of(Reason.PRICE_HISTORY_WARMUP, 1), observed.latestFor(strategy).reasons());
        now[0] = now[0].plusSeconds(86_410);
        service.monitorStrategies();

        Assertions.assertEquals(Status.EVALUATED, observed.latestFor(strategy).status());
        verify(alertService).saveAlert(any(AlertRecord.class));
    }

    @Test
    void exposesOnlyAFreshMatchingVersionAndClearsObservationOnStrategyQueryFailure() {
        Instant[] now = {Instant.parse("2026-04-16T12:00:00Z")};
        var observed = observationsAt(now);
        StrategyConfig strategy = whaleStrategy("BTC-USDT");
        StrategyService strategyService = mock(StrategyService.class);
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenAnswer(call -> fusedQuote(now[0], "100"));
        when(marketDataService.getKlineData(any())).thenReturn(minuteKlines(kline("1", "100")));
        boolean[] run = {true};
        ScheduledJobCoordinator coordinator = (job, action) -> run[0] && scheduledJobCoordinator.run(job, action);
        StrategyMonitorService service = new StrategyMonitorService(strategyService, mock(AlertService.class),
                coordinator, mockRedisTemplateWithValueOps(), marketDataService, symbolConfigService,
                observed, (SimpleMeterRegistry) null);

        Assertions.assertNull(observed.latestFor(strategy));
        service.monitorStrategies();
        var firstSnapshot = observed.snapshot();
        var first = firstSnapshot.latestFor(strategy);
        Assertions.assertEquals(now[0].plusSeconds(30), first.validUntil());
        strategy.setUpdatedAt(java.time.LocalDateTime.parse("2026-04-16T12:00:01"));
        strategy.setTriggerCount(1L);
        Assertions.assertSame(first, observed.latestFor(strategy));
        strategy.setTenantId(2L);
        Assertions.assertNull(observed.latestFor(strategy));
        strategy.setTenantId(1L);
        strategy.setEnabled(false);
        Assertions.assertNull(observed.latestFor(strategy));
        strategy.setEnabled(true);
        strategy.setVersion(2);
        Assertions.assertNull(observed.latestFor(strategy));
        strategy.setVersion(1);
        Assertions.assertNull(new StrategyEvaluationObservations().latestFor(strategy));

        run[0] = false;
        now[0] = now[0].plusSeconds(20);
        service.monitorStrategies();
        Assertions.assertSame(first, observed.latestFor(strategy));
        now[0] = now[0].plusSeconds(10);
        Assertions.assertNull(observed.latestFor(strategy));

        run[0] = true;
        service.monitorStrategies();
        Assertions.assertEquals(now[0], observed.latestFor(strategy).observedAt());
        Assertions.assertSame(first, firstSnapshot.latestFor(strategy));
        when(strategyService.listEnabledStrategiesForMonitoring()).thenThrow(new IllegalStateException("read failed"));
        Assertions.assertThrows(IllegalStateException.class, service::monitorStrategies);
        Assertions.assertNull(observed.latestFor(strategy));
    }

    private StrategyEvaluationObservations observationsAt(Instant[] now) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now[0]);
        return new StrategyEvaluationObservations(clock);
    }

    private StrategyConfig whaleStrategy(String symbols) {
        return StrategyConfig.builder().id(20L).tenantId(1L).version(1).enabled(true)
                .strategyType("WHALE_TRADE").symbols(symbols).parameters(Map.of("minAmount", 100000.0)).build();
    }

    private StrategyConfig priceStrategy(int minutes) {
        return StrategyConfig.builder().id(21L).tenantId(1L).version(1).enabled(true)
                .strategyType("PRICE_SPIKE").symbols("BTC-USDT")
                .parameters(Map.of("threshold", 5.0, "timeWindow", minutes)).build();
    }

    private MarketDataDTO.PriceData fusedQuote(Instant now, String price) {
        return MarketDataDTO.PriceData.builder().quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT)
                .availability(QuoteAvailability.AVAILABLE).generatedAt(now.toEpochMilli()).updateTime(now)
                .validUntil(now.plusSeconds(60)).price(new BigDecimal(price)).build();
    }

    private MarketDataDTO.KlineResponse minuteKlines(MarketDataDTO.KlineData... samples) {
        return MarketDataDTO.KlineResponse.builder().data(List.of(samples)).count(samples.length).build();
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
        when(valueOperations.setIfAbsent(anyString(), eq("1"), eq(StrategyTriggers.COOLDOWN))).thenReturn(true);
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

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        StrategyService strategyService = mock(StrategyService.class);
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getCurrentQuote("BTC-USDT", "fused")).thenReturn(MarketDataDTO.PriceData.builder()
                .quoteOrigin(MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT).availability(QuoteAvailability.AVAILABLE)
                .generatedAt(System.currentTimeMillis())
                .updateTime(Instant.now()).validUntil(Instant.now().plusSeconds(60))
                .symbol("BTC-USDT").price(new BigDecimal("63200")).build());
        StrategyMonitorService metered = new StrategyMonitorService(
                strategyService, mock(AlertService.class), scheduledJobCoordinator,
                mockRedisTemplateWithValueOps(), marketDataService, symbolConfigService, observations, registry);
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
                symbolConfigService,
                observations,
                (SimpleMeterRegistry) null);
    }

    private void setCollectableSymbols(String... symbols) {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(java.util.Arrays.stream(symbols)
                .map(symbol -> SymbolConfig.builder().symbol(symbol).build())
                .toList());
    }

    private MarketDataDTO.KlineData kline(String volume, String quoteVolume) {
        return MarketDataDTO.KlineData.builder()
                .volume(volume)
                .quoteVolume(quoteVolume)
                .build();
    }
}
