package com.crypto.api.service.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.context.ApplicationContext;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Isolated
class TradingStrategyRegistryTest {

    @Test
    void resolveShouldAskSpringForFreshPrototypeForEachRun() {
        Locale previous = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            ApplicationContext context = mock(ApplicationContext.class);
            RsiStrategy registered = new RsiStrategy();
            RsiStrategy firstRun = new RsiStrategy();
            RsiStrategy secondRun = new RsiStrategy();
            when(context.getBean(RsiStrategy.class)).thenReturn(firstRun, secondRun);

            TradingStrategyRegistry registry = new TradingStrategyRegistry(List.of(registered), context);

            assertSame(firstRun, registry.resolve("rsi"));
            assertSame(secondRun, registry.resolve("RSI"));
            assertNotSame(registered, firstRun);
        } finally {
            Locale.setDefault(previous);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }
    }
}
