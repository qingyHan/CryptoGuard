package com.crypto.api.service.strategy;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TradingStrategyRegistryTest {

    @Test
    void resolveShouldAskSpringForFreshPrototypeForEachRun() {
        ApplicationContext context = mock(ApplicationContext.class);
        MacdStrategy registered = new MacdStrategy();
        MacdStrategy firstRun = new MacdStrategy();
        MacdStrategy secondRun = new MacdStrategy();
        when(context.getBean(MacdStrategy.class)).thenReturn(firstRun, secondRun);

        TradingStrategyRegistry registry = new TradingStrategyRegistry(List.of(registered), context);

        assertSame(firstRun, registry.resolve("macd"));
        assertSame(secondRun, registry.resolve("MACD"));
        assertNotSame(registered, firstRun);
    }
}
