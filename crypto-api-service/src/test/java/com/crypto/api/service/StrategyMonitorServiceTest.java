package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StrategyMonitorServiceTest {

    private final ScheduledJobCoordinator scheduledJobCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };
    private final MarketDataService marketDataService = mock(MarketDataService.class);

    @Test
    void getStrategySymbolsShouldMatchNormalizedDashedSymbols() {
        StrategyMonitorService service = newService(mock(RedisTemplate.class));

        StrategyConfig strategy = StrategyConfig.builder()
                .id(1L)
                .symbols("btc_usdt, ETH-USDT")
                .build();

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getStrategySymbols(strategy));
    }

    @Test
    void getStrategySymbolsShouldReturnEmptyListWhenConfiguredSymbolsAreUnsupported() {
        StrategyMonitorService service = newService(mock(RedisTemplate.class));

        StrategyConfig strategy = StrategyConfig.builder()
                .id(2L)
                .symbols("LINK-USDT")
                .build();

        Assertions.assertTrue(service.getStrategySymbols(strategy).isEmpty());
    }

    @Test
    void getStrategySymbolsShouldReturnAllSupportedSymbolsForWildcard() {
        StrategyMonitorService service = newService(mock(RedisTemplate.class));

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
        ValueOperations<String, Object> valueOperations = redisTemplate.opsForValue();
        when(valueOperations.get("market:price:fused:BTC-USDT")).thenReturn("63000.50");
        StrategyMonitorService service = newService(redisTemplate);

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

    @SuppressWarnings("unchecked")
    private RedisTemplate<String, Object> mockRedisTemplateWithValueOps() {
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        return redisTemplate;
    }

    private StrategyMonitorService newService(RedisTemplate<String, Object> redisTemplate) {
        return new StrategyMonitorService(
                mock(StrategyService.class),
                mock(AlertService.class),
                scheduledJobCoordinator,
                redisTemplate,
                marketDataService);
    }
}
