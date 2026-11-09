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
    void onlyThePairsTheCollectorActuallyCollectsAreFusedAndCounted() {
        // N-16：此前按目录里的全部活跃交易对融合（本地栈 13 个，实际只采 2 个），其余 11 个永远「降级」，全局覆盖率失真
        FusionPriceEngine fusionPriceEngine = mock(FusionPriceEngine.class);
        SymbolMappingClient symbolMappingClient = mock(SymbolMappingClient.class);
        CollectorLeadershipCoordinator leadershipCoordinator = mock(CollectorLeadershipCoordinator.class);
        when(leadershipCoordinator.isLeadershipActive()).thenReturn(true);
        when(symbolMappingClient.getStdSymbols()).thenReturn(java.util.List.of(
                "BTC-USDT", "ETH-USDT", "SOL-USDT", "BNB-USDT", "XRP-USDT"));
        OkxApiProperties okx = new OkxApiProperties();
        okx.setSymbols(java.util.List.of("BTC-USDT", "ETH-USDT"));
        BinanceProperties binance = new BinanceProperties();
        binance.setEnabled(true);
        binance.setSymbols(java.util.List.of("btcusdt"));
        BybitProperties bybit = new BybitProperties();
        bybit.setEnabled(false);

        FusedMarketScheduler scheduler = new FusedMarketScheduler(
                fusionPriceEngine, symbolMappingClient, okx, binance, bybit, leadershipCoordinator);
        ReflectionTestUtils.setField(scheduler, "enabled", true);
        scheduler.refreshFusedPrices();

        verify(fusionPriceEngine).updateFusedMarketState("BTC-USDT");
        verify(fusionPriceEngine).updateFusedMarketState("ETH-USDT");
        verify(fusionPriceEngine, never()).updateFusedMarketState("SOL-USDT");
        verify(fusionPriceEngine, org.mockito.Mockito.times(2)).updateFusedMarketState(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void anExchangeWithoutAWhitelistCollectsWhatTheMappingGivesIt() {
        FusionPriceEngine fusionPriceEngine = mock(FusionPriceEngine.class);
        SymbolMappingClient symbolMappingClient = mock(SymbolMappingClient.class);
        CollectorLeadershipCoordinator leadershipCoordinator = mock(CollectorLeadershipCoordinator.class);
        when(leadershipCoordinator.isLeadershipActive()).thenReturn(true);
        when(symbolMappingClient.getSourceSymbols("okx")).thenReturn(java.util.List.of("SOL-USDT"));
        OkxApiProperties okx = new OkxApiProperties();
        okx.setSymbols(java.util.List.of());
        BinanceProperties binance = new BinanceProperties();
        binance.setEnabled(false);
        BybitProperties bybit = new BybitProperties();
        bybit.setEnabled(false);

        FusedMarketScheduler scheduler = new FusedMarketScheduler(
                fusionPriceEngine, symbolMappingClient, okx, binance, bybit, leadershipCoordinator);
        ReflectionTestUtils.setField(scheduler, "enabled", true);
        scheduler.refreshFusedPrices();

        verify(fusionPriceEngine).updateFusedMarketState("SOL-USDT");
        verify(fusionPriceEngine, org.mockito.Mockito.times(1)).updateFusedMarketState(org.mockito.ArgumentMatchers.anyString());
    }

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
