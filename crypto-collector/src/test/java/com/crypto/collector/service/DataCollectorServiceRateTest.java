package com.crypto.collector.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

class DataCollectorServiceRateTest {

    @Test
    void computeMessagesPerSecondShouldUseRealDelta() {
        double mps = DataCollectorService.computeMessagesPerSecond(120, 220, 1_000, 2_000);
        Assertions.assertEquals(100.0d, mps, 0.0001d);
    }

    @Test
    void computeMessagesPerSecondShouldReturnZeroWhenNoProgress() {
        double noCountDelta = DataCollectorService.computeMessagesPerSecond(200, 200, 1_000, 2_000);
        double noTimeDelta = DataCollectorService.computeMessagesPerSecond(100, 200, 2_000, 2_000);

        Assertions.assertEquals(0.0d, noCountDelta, 0.0001d);
        Assertions.assertEquals(0.0d, noTimeDelta, 0.0001d);
    }

    @Test
    void partitionSymbolsShouldChunkAndDeduplicate() {
        List<List<String>> groups = DataCollectorService.partitionSymbols(
                List.of("BTC-USDT", "ETH-USDT", "BTC-USDT", "SOL-USDT", "BNB-USDT"),
                2);

        Assertions.assertEquals(
                List.of(
                        List.of("BTC-USDT", "ETH-USDT"),
                        List.of("SOL-USDT", "BNB-USDT")),
                groups);
    }

    @Test
    void selectLoadSheddingSymbolsShouldPreferConfiguredCoreSymbols() {
        List<String> selected = DataCollectorService.selectLoadSheddingSymbols(
                List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"),
                List.of("ETH-USDT", "BNB-USDT"));

        Assertions.assertEquals(List.of("ETH-USDT"), selected);
    }

    @Test
    void selectLoadSheddingSymbolsShouldFallbackToFirstSymbolWhenCoreMisses() {
        List<String> selected = DataCollectorService.selectLoadSheddingSymbols(
                List.of("SOL-USDT", "BNB-USDT"),
                List.of("BTC-USDT", "ETH-USDT"));

        Assertions.assertEquals(List.of("SOL-USDT"), selected);
    }

    @Test
    void evaluateLoadSheddingTransitionShouldActivateAfterPressureWindow() {
        DataCollectorService.LoadSheddingDecision decision = DataCollectorService.evaluateLoadSheddingTransition(
                true,
                false,
                true,
                30_000L,
                0L,
                0L,
                10_000L,
                120_000L);

        Assertions.assertEquals(30_000L, decision.nextPressureSinceMs());
        Assertions.assertEquals(0L, decision.nextRecoverySinceMs());
        Assertions.assertEquals(DataCollectorService.LoadSheddingAction.NOOP, decision.action());

        DataCollectorService.LoadSheddingDecision activated = DataCollectorService.evaluateLoadSheddingTransition(
                true,
                false,
                true,
                45_000L,
                30_000L,
                0L,
                10_000L,
                120_000L);

        Assertions.assertEquals(DataCollectorService.LoadSheddingAction.ACTIVATE_REDUCED, activated.action());
        Assertions.assertEquals("ingress_pressure", activated.reason());
    }

    @Test
    void evaluateLoadSheddingTransitionShouldRestoreAfterRecoveryWindow() {
        DataCollectorService.LoadSheddingDecision decision = DataCollectorService.evaluateLoadSheddingTransition(
                true,
                true,
                false,
                60_000L,
                20_000L,
                0L,
                10_000L,
                15_000L);

        Assertions.assertEquals(0L, decision.nextPressureSinceMs());
        Assertions.assertEquals(60_000L, decision.nextRecoverySinceMs());
        Assertions.assertEquals(DataCollectorService.LoadSheddingAction.NOOP, decision.action());

        DataCollectorService.LoadSheddingDecision restored = DataCollectorService.evaluateLoadSheddingTransition(
                true,
                true,
                false,
                80_500L,
                0L,
                60_000L,
                10_000L,
                15_000L);

        Assertions.assertEquals(DataCollectorService.LoadSheddingAction.RESTORE_FULL, restored.action());
        Assertions.assertEquals("pressure_recovered", restored.reason());
    }

    @Test
    void evaluateLoadSheddingTransitionShouldRestoreWhenFeatureDisabled() {
        DataCollectorService.LoadSheddingDecision decision = DataCollectorService.evaluateLoadSheddingTransition(
                false,
                true,
                true,
                12_345L,
                10_000L,
                2_000L,
                30_000L,
                120_000L);

        Assertions.assertEquals(0L, decision.nextPressureSinceMs());
        Assertions.assertEquals(12_345L, decision.nextRecoverySinceMs());
        Assertions.assertEquals(DataCollectorService.LoadSheddingAction.RESTORE_FULL, decision.action());
        Assertions.assertEquals("disabled", decision.reason());
    }

    @Test
    void buildTrackedSymbolsSnapshotShouldNormalizeAndDeduplicateAcrossSources() {
        Set<String> tracked = DataCollectorService.buildTrackedSymbolsSnapshot(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btc-usdt", "DOGEUSDT"),
                List.of("btcusdt", "ethusdt", "solusdt"),
                sourceSymbol -> switch (sourceSymbol) {
                    case "btcusdt" -> "BTC-USDT";
                    case "ethusdt" -> "ETH-USDT";
                    default -> null;
                });

        Assertions.assertEquals(Set.of("BTC-USDT", "ETH-USDT", "DOGE-USDT", "SOL-USDT"), tracked);
    }
}
