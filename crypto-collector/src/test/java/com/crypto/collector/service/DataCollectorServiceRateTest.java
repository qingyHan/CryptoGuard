package com.crypto.collector.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import com.crypto.common.control.DqControlStateJson;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

class DataCollectorServiceRateTest {

    @Test
    void duplicateAndIncompleteWireControlsAreFailuresRatherThanReleaseCommands() {
        String complete = DqRemediationFixtures.json(Map.of());
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> DqRemediationCommand.fromJson(complete.replaceFirst("\\{", "{\"active\":false,"), 10_000L));
        Map<String, Object> incomplete = DqRemediationFixtures.complete(Map.of());
        incomplete.remove("measures");
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> DqRemediationCommand.fromJson(com.crypto.common.control.DqControlStateJson.write(incomplete), 10_000L));
    }

    @Test
    void anActiveControlRequiresAFiniteDeadlineAndReadFailuresCannotExtendIt() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> DqRemediationCommand.fromPayload(Map.of("active", true), 10_000L));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> DqRemediationCommand.fromPayload(Map.of("active", "true", "expireAt", 60_000L), 10_000L));
        var command = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.of("active", true, "expireAt", 60_000L)), 10_000L);
        var retained = command.afterReadFailure(20_000L).afterReadFailure(40_000L);
        Assertions.assertTrue(retained.active());
        Assertions.assertEquals(60_000L, retained.expireAt());
        Assertions.assertEquals("UNAVAILABLE", retained.toMap().get("readStatus"));
        Assertions.assertFalse(retained.afterReadFailure(60_000L).active());
    }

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
        List<List<String>> groups = CollectorSymbolPlanner.partitionSymbols(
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
        List<String> selected = CollectorLoadSheddingPolicy.selectSymbols(
                List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"),
                List.of("ETH-USDT", "BNB-USDT"));

        Assertions.assertEquals(List.of("ETH-USDT"), selected);
    }

    @Test
    void selectLoadSheddingSymbolsShouldFallbackToFirstSymbolWhenCoreMisses() {
        List<String> selected = CollectorLoadSheddingPolicy.selectSymbols(
                List.of("SOL-USDT", "BNB-USDT"),
                List.of("BTC-USDT", "ETH-USDT"));

        Assertions.assertEquals(List.of("SOL-USDT"), selected);
    }

    @Test
    void applyDqSuppressionShouldKeepConfiguredSymbolsWhenCommandInactive() {
        DqRemediationCommand command = DqRemediationCommand.inactive("missing-plan");

        List<String> selected = CollectorLoadSheddingPolicy.applyDqSuppression(
                List.of("btcusdt", "ethusdt"),
                command,
                "BINANCE",
                DataCollectorServiceRateTest::normalizeBinanceStd);

        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), selected);
    }

    @Test
    void applyDqSuppressionShouldPauseMatchingExchange() {
        DqRemediationCommand command = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.ofEntries(
                entry("active", true),
                entry("action", "PAUSE_EXCHANGE_AND_REDUCE_LOAD"),
                entry("scope", "EXCHANGE"),
                entry("exchange", "BYBIT"),
                entry("suppressedSymbols", List.of("BTC-USDT")),
                entry("pauseExchange", true),
                entry("forceLoadShedding", true),
                entry("expireAt", 60_000L),
                entry("updatedAt", 1_000L))), 10_000L);

        List<String> selected = CollectorLoadSheddingPolicy.applyDqSuppression(
                List.of("BTC-USDT", "ETH-USDT"),
                command,
                "BYBIT",
                BinanceEndpointManager::normalizeToStdSymbol);

        Assertions.assertEquals(List.of(), selected);
    }

    @Test
    void applyDqSuppressionShouldFilterOnlyMatchingStdSymbolsInOrder() {
        DqRemediationCommand command = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.ofEntries(
                entry("active", true),
                entry("action", "SUPPRESS_SYMBOLS"),
                entry("scope", "SYMBOL"),
                entry("exchange", "BINANCE"),
                entry("suppressedSymbols", List.of("BTC-USDT", "DOGE-USDT")),
                entry("expireAt", 60_000L),
                entry("updatedAt", 1_000L))), 10_000L);

        List<String> selected = CollectorLoadSheddingPolicy.applyDqSuppression(
                List.of("btcusdt", "ethusdt", "solusdt"),
                command,
                "BINANCE",
                DataCollectorServiceRateTest::normalizeBinanceStd);

        Assertions.assertEquals(List.of("ethusdt", "solusdt"), selected);
    }

    @Test
    void evaluateLoadSheddingTransitionShouldActivateAfterPressureWindow() {
        CollectorLoadSheddingPolicy.LoadSheddingDecision decision = CollectorLoadSheddingPolicy.evaluateTransition(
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
        Assertions.assertEquals(CollectorLoadSheddingPolicy.LoadSheddingAction.NOOP, decision.action());

        CollectorLoadSheddingPolicy.LoadSheddingDecision activated = CollectorLoadSheddingPolicy.evaluateTransition(
                true,
                false,
                true,
                45_000L,
                30_000L,
                0L,
                10_000L,
                120_000L);

        Assertions.assertEquals(CollectorLoadSheddingPolicy.LoadSheddingAction.ACTIVATE_REDUCED, activated.action());
        Assertions.assertEquals("ingress_pressure", activated.reason());
    }

    @Test
    void evaluateLoadSheddingTransitionShouldRestoreAfterRecoveryWindow() {
        CollectorLoadSheddingPolicy.LoadSheddingDecision decision = CollectorLoadSheddingPolicy.evaluateTransition(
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
        Assertions.assertEquals(CollectorLoadSheddingPolicy.LoadSheddingAction.NOOP, decision.action());

        CollectorLoadSheddingPolicy.LoadSheddingDecision restored = CollectorLoadSheddingPolicy.evaluateTransition(
                true,
                true,
                false,
                80_500L,
                0L,
                60_000L,
                10_000L,
                15_000L);

        Assertions.assertEquals(CollectorLoadSheddingPolicy.LoadSheddingAction.RESTORE_FULL, restored.action());
        Assertions.assertEquals("pressure_recovered", restored.reason());
    }

    @Test
    void evaluateLoadSheddingTransitionShouldRestoreWhenFeatureDisabled() {
        CollectorLoadSheddingPolicy.LoadSheddingDecision decision = CollectorLoadSheddingPolicy.evaluateTransition(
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
        Assertions.assertEquals(CollectorLoadSheddingPolicy.LoadSheddingAction.RESTORE_FULL, decision.action());
        Assertions.assertEquals("disabled", decision.reason());
    }

    @Test
    void planLoadProfileShouldActivateCoreSymbolsWhenIngressPressureActivates() {
        CollectorLoadSheddingPolicy.LoadProfilePlan plan = CollectorLoadSheddingPolicy.planLoadProfile(
                List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"),
                List.of("btcusdt", "ethusdt", "solusdt"),
                List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"),
                DqRemediationCommand.inactive("missing-plan"),
                new CollectorLoadSheddingPolicy.LoadSheddingDecision(
                        30_000L,
                        0L,
                        CollectorLoadSheddingPolicy.LoadSheddingAction.ACTIVATE_REDUCED,
                        "ingress_pressure"),
                false,
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                DataCollectorServiceRateTest::normalizeBinanceStd);

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), plan.okxSymbols());
        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), plan.binanceSymbols());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), plan.bybitSymbols());
        Assertions.assertTrue(plan.loadSheddingActive());
        Assertions.assertTrue(plan.ingressLoadSheddingActive());
        Assertions.assertEquals("ingress:ingress_pressure", plan.reason());
    }

    @Test
    void planLoadProfileShouldApplyDqSuppressionBeforeForcedCoreSelection() {
        DqRemediationCommand command = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.ofEntries(
                entry("active", true),
                entry("action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS"),
                entry("scope", "SYMBOL"),
                entry("exchange", "BINANCE"),
                entry("suppressedSymbols", List.of("BTC-USDT")),
                entry("forceLoadShedding", true),
                entry("reason", "dqIncident=ALERT"),
                entry("expireAt", 60_000L),
                entry("updatedAt", 1_000L))), 10_000L);

        CollectorLoadSheddingPolicy.LoadProfilePlan plan = CollectorLoadSheddingPolicy.planLoadProfile(
                List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"),
                List.of("btcusdt", "ethusdt", "solusdt"),
                List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"),
                command,
                new CollectorLoadSheddingPolicy.LoadSheddingDecision(
                        0L,
                        30_000L,
                        CollectorLoadSheddingPolicy.LoadSheddingAction.NOOP,
                        "pressure_recovered"),
                false,
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                DataCollectorServiceRateTest::normalizeBinanceStd);

        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), plan.okxSymbols());
        Assertions.assertEquals(List.of("ethusdt"), plan.binanceSymbols());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), plan.bybitSymbols());
        Assertions.assertTrue(plan.loadSheddingActive());
        Assertions.assertFalse(plan.ingressLoadSheddingActive());
        Assertions.assertEquals(
                "dq_remediation:reduce_load_and_suppress_symbols,dqIncident=ALERT",
                plan.reason());
    }

    @Test
    void buildTrackedSymbolsSnapshotShouldNormalizeAndDeduplicateAcrossSources() {
        Set<String> tracked = CollectorSymbolPlanner.buildTrackedSymbolsSnapshot(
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

    @Test
    void dqRemediationCommandShouldNormalizeSymbolsAndExposeLifecycleStatus() {
        DqRemediationCommand command = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.ofEntries(
                entry("active", true),
                entry("action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS"),
                entry("scope", "SYMBOL"),
                entry("exchange", "okx"),
                entry("suppressedSymbols", List.of("btcusdt", "ETH-USDT", "btcusdt")),
                entry("forceLoadShedding", true),
                entry("pauseExchange", false),
                entry("reason", "dqIncident=ALERT"),
                entry("incidentStatus", "ALERT"),
                entry("incidentLifecycleStatus", "MITIGATING"),
                entry("expireAt", 60_000L),
                entry("updatedAt", 1_000L))), 10_000L);

        Assertions.assertTrue(command.active());
        Assertions.assertEquals("MULTIPLE", command.scope());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), command.suppressedSymbolsFor("OKX"));
        Assertions.assertTrue(command.suppressedSymbolsFor("BINANCE").isEmpty());
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), command.suppressedSymbols());
        Assertions.assertEquals("MITIGATING", command.toMap().get("incidentLifecycleStatus"));
    }

    @Test
    void readFailuresExpireOnlyTheDueMeasureAndNeverExtendTheRemainingOne() {
        var suppression = new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS,
                "BINANCE", List.of("BTC-USDT"), 10_000L, 70_000L);
        var reduction = new DqRemediationMeasure(DqRemediationMeasure.Kind.REDUCE_LOAD,
                "", List.of(), 30_000L, 150_000L);
        var control = new DqRemediationControl(2, List.of(suppression, reduction), "partial evidence",
                "ALERT", 30_000L, 30_000L, 150_000L);
        var command = DqRemediationCommand.fromJson(DqControlStateJson.write(control), 40_000L);
        Assertions.assertEquals(List.of("ethusdt"), CollectorLoadSheddingPolicy.applyDqSuppression(
                List.of("btcusdt", "ethusdt"), command, "BINANCE", DataCollectorServiceRateTest::normalizeBinanceStd));
        var firstExpired = command.afterReadFailure(70_000L);
        Assertions.assertEquals(List.of("btcusdt", "ethusdt"), CollectorLoadSheddingPolicy.applyDqSuppression(
                List.of("btcusdt", "ethusdt"), firstExpired, "BINANCE", DataCollectorServiceRateTest::normalizeBinanceStd));
        Assertions.assertTrue(firstExpired.forceLoadShedding());
        Assertions.assertEquals(List.of(reduction), firstExpired.control().measures());
        Assertions.assertFalse(firstExpired.afterReadFailure(150_000L).active());
    }

    @Test
    void explicitGlobalSymbolSuppressionAppliesToEveryExchangeWithoutPausingOtherSymbols() {
        var command = DqRemediationCommand.fromPayload(DqRemediationFixtures.complete(Map.of("exchange", "")), 10_000L);
        for (String exchange : List.of("OKX", "BINANCE", "BYBIT")) {
            Assertions.assertEquals(List.of("ETH-USDT"), CollectorLoadSheddingPolicy.applyDqSuppression(
                    List.of("BTC-USDT", "ETH-USDT"), command, exchange, java.util.function.Function.identity()));
        }
        Assertions.assertFalse(command.pauseExchange());
        Assertions.assertFalse(command.forceLoadShedding());
    }

    private static String normalizeBinanceStd(String symbol) {
        return BinanceEndpointManager.normalizeToStdSymbol(symbol);
    }
}
