package com.crypto.api.service;

import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.service.impl.StrategyServiceImpl;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrategyServiceImplTest {

    @Mock
    private StrategyConfigMapper strategyConfigMapper;

    @Mock
    private SymbolConfigService symbolConfigService;

    private StrategyServiceImpl strategyService;

    @BeforeEach
    void setUp() {
        strategyService = new StrategyServiceImpl(strategyConfigMapper, symbolConfigService);
    }

    @Test
    void validateStrategyShouldRejectUnknownSymbol() {
        mockCollectableSymbols();
        StrategyDTO dto = baseStrategy("DOGE-USDT");
        Assertions.assertFalse(strategyService.validateStrategy(dto));
    }

    @Test
    void validateStrategyShouldAllowWildcardSymbol() {
        StrategyDTO dto = baseStrategy("*");
        Assertions.assertTrue(strategyService.validateStrategy(dto));
    }

    @Test
    void createStrategyShouldNormalizeAndDeduplicateSymbols() {
        mockCollectableSymbols();
        when(strategyConfigMapper.insert(any(StrategyConfig.class))).thenAnswer(invocation -> {
            StrategyConfig strategy = invocation.getArgument(0);
            strategy.setId(101L);
            return 1;
        });

        StrategyConfig created = strategyService.createStrategy(baseStrategy("btcusdt, ETH_USDT,btc-usdt"));
        Assertions.assertEquals("BTC-USDT,ETH-USDT", created.getSymbols());

        ArgumentCaptor<StrategyConfig> captor = ArgumentCaptor.forClass(StrategyConfig.class);
        verify(strategyConfigMapper).insert(captor.capture());
        Assertions.assertEquals("BTC-USDT,ETH-USDT", captor.getValue().getSymbols());
    }

    private void mockCollectableSymbols() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build(),
                SymbolConfig.builder().symbol("SOL-USDT").build()));
    }

    private StrategyDTO baseStrategy(String symbols) {
        return StrategyDTO.builder()
                .strategyName("unit-test-strategy")
                .strategyType("PRICE_SPIKE")
                .symbols(symbols)
                .parameters(Map.of("threshold", 5, "timeWindow", 60))
                .enabled(true)
                .description("test")
                .build();
    }
}
