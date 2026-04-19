package com.crypto.api.service;

import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.List;

import static org.mockito.Mockito.mock;

class StrategyMonitorServiceTest {

    private final ScheduledJobCoordinator scheduledJobCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void getStrategySymbolsShouldMatchNormalizedDashedSymbols() {
        StrategyMonitorService service = new StrategyMonitorService(
                mock(StrategyService.class),
                mock(AlertService.class),
                scheduledJobCoordinator,
                mock(RedisTemplate.class));

        StrategyConfig strategy = StrategyConfig.builder()
                .id(1L)
                .symbols("btc_usdt, ETH-USDT")
                .build();

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), service.getStrategySymbols(strategy));
    }

    @Test
    void getStrategySymbolsShouldReturnEmptyListWhenConfiguredSymbolsAreUnsupported() {
        StrategyMonitorService service = new StrategyMonitorService(
                mock(StrategyService.class),
                mock(AlertService.class),
                scheduledJobCoordinator,
                mock(RedisTemplate.class));

        StrategyConfig strategy = StrategyConfig.builder()
                .id(2L)
                .symbols("LINK-USDT")
                .build();

        Assertions.assertTrue(service.getStrategySymbols(strategy).isEmpty());
    }

    @Test
    void getStrategySymbolsShouldReturnAllSupportedSymbolsForWildcard() {
        StrategyMonitorService service = new StrategyMonitorService(
                mock(StrategyService.class),
                mock(AlertService.class),
                scheduledJobCoordinator,
                mock(RedisTemplate.class));

        StrategyConfig strategy = StrategyConfig.builder()
                .id(3L)
                .symbols("*")
                .build();

        Assertions.assertEquals(
                List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT", "XRP-USDT", "ADA-USDT", "DOGE-USDT"),
                service.getStrategySymbols(strategy));
    }
}
