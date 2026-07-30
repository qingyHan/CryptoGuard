package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FusedMarketSchedulerTest {

    @Test
    void standbyReplicaMustNotPublishFusedState() {
        FusionPriceEngine fusionPriceEngine = mock(FusionPriceEngine.class);
        SymbolMappingClient symbolMappingClient = mock(SymbolMappingClient.class);
        CollectorLeadershipCoordinator leadershipCoordinator = mock(CollectorLeadershipCoordinator.class);
        when(leadershipCoordinator.isLeadershipActive()).thenReturn(false);

        FusedMarketScheduler scheduler = new FusedMarketScheduler(
                fusionPriceEngine,
                symbolMappingClient,
                new OkxApiProperties(),
                new BinanceProperties(),
                new BybitProperties(),
                leadershipCoordinator);
        ReflectionTestUtils.setField(scheduler, "enabled", true);

        scheduler.refreshFusedPrices();

        verify(symbolMappingClient, never()).getStdSymbols();
        verify(fusionPriceEngine, never()).updateFusedMarketState(org.mockito.ArgumentMatchers.anyString());
    }
}
