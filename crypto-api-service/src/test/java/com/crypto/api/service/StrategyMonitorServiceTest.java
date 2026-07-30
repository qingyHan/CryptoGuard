package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.RedisTemplate;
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
        StrategyMonitorService service = newService(mockRedisTemplate());

        StrategyConfig strategy = StrategyConfig.builder()
                .id(1L)
                .symbols("btc_usdt, ETH-USDT")
                .build();

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getStrategySymbols(strategy));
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
    void fetchCurrentPricesShouldPreferRedisFusedPrice() {
        RedisTemplate<String, Object> redisTemplate = mockRedisTemplateWithValueOps();
        StringRedisTemplate stringRedisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> stringValueOperations = mock();
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringValueOperations.get("market:price:fused:BTC-USDT")).thenReturn("63000.50");
        StrategyMonitorService service = newService(
                redisTemplate, stringRedisTemplate, mock(StrategyService.class), mock(AlertService.class));

        Map<String, BigDecimal> prices = service.fetchCurrentPrices();

        Assertions.assertEquals(0, new BigDecimal("63000.50").compareTo(prices.get("BTC-USDT")));
        verify(marketDataService, never()).getRealtimePrice("BTC-USDT");
    }

    @Test
    void fetchCurrentPricesShouldUseLocalMarketServiceWhenRedisPriceMissing() {
        RedisTemplate<String, Object> redisTemplate = mockRedisTemplateWithValueOps();
        when(marketDataService.getRealtimePrice("ETH-USDT")).thenReturn(MarketDataDTO.PriceData.builder()
                .symbol("ETH-USDT")
                .price(new BigDecimal("3200.25"))
                .build());
        StrategyMonitorService service = newService(redisTemplate);

        Map<String, BigDecimal> prices = service.fetchCurrentPrices();

        Assertions.assertEquals(0, new BigDecimal("3200.25").compareTo(prices.get("ETH-USDT")));
        verify(marketDataService).getRealtimePrice("ETH-USDT");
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
        RedisTemplate<String, Object> redisTemplate = mockRedisTemplateWithValueOps();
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
        when(marketDataService.getRealtimePrice("BTC-USDT")).thenReturn(MarketDataDTO.PriceData.builder()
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
        RedisTemplate<String, Object> redisTemplate = mockRedisTemplateWithValueOps();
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
        when(marketDataService.getRealtimePrice("ETH-USDT")).thenReturn(MarketDataDTO.PriceData.builder()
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
    void monitorStrategiesShouldSkipBlankStrategyTypeWithoutNoisyFailure() {
        RedisTemplate<String, Object> redisTemplate = mockRedisTemplateWithValueOps();
        StrategyService strategyService = mock(StrategyService.class);
        AlertService alertService = mock(AlertService.class);
        StrategyConfig strategy = StrategyConfig.builder()
                .id(12L)
                .strategyName("legacy blank type")
                .symbols("BTC-USDT")
                .parameters(Map.of("threshold", 5))
                .build();
        when(strategyService.listEnabledStrategiesForMonitoring()).thenReturn(List.of(strategy));
        when(marketDataService.getRealtimePrice("BTC-USDT")).thenReturn(MarketDataDTO.PriceData.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("65000"))
                .build());

        StrategyMonitorService service = newService(redisTemplate, strategyService, alertService);
        service.monitorStrategies();

        verify(alertService, never()).saveAlert(any(AlertRecord.class));
        verify(strategyService, never()).updateTriggerInfo(12L);
    }

    private RedisTemplate<String, Object> mockRedisTemplate() {
        return mock();
    }

    private ValueOperations<String, Object> mockValueOperations() {
        return mock();
    }

    private RedisTemplate<String, Object> mockRedisTemplateWithValueOps() {
        RedisTemplate<String, Object> redisTemplate = mockRedisTemplate();
        ValueOperations<String, Object> valueOperations = mockValueOperations();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        return redisTemplate;
    }

    private StrategyMonitorService newService(RedisTemplate<String, Object> redisTemplate) {
        return newService(redisTemplate, mock(StrategyService.class), mock(AlertService.class));
    }

    private StrategyMonitorService newService(
            RedisTemplate<String, Object> redisTemplate,
            StrategyService strategyService,
            AlertService alertService) {
        StringRedisTemplate stringRedisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> stringValueOperations = mock();
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        return newService(redisTemplate, stringRedisTemplate, strategyService, alertService);
    }

    private StrategyMonitorService newService(
            RedisTemplate<String, Object> redisTemplate,
            StringRedisTemplate stringRedisTemplate,
            StrategyService strategyService,
            AlertService alertService) {
        return new StrategyMonitorService(
                strategyService,
                alertService,
                scheduledJobCoordinator,
                redisTemplate,
                stringRedisTemplate,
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
