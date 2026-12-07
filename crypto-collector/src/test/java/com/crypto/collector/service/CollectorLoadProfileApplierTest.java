package com.crypto.collector.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

class CollectorLoadProfileApplierTest {

    @Test
    void anUnconfirmedRuntimeMustReapplyEvenWhenItsRememberedFieldsMatchTheTarget() {
        var target = new CollectorLoadProfileState(List.of("ETH-USDT"), List.of(), List.of(), false, false);
        List<CollectorLoadProfileState> switched = new ArrayList<>();
        List<CollectorLoadProfileState> committed = new ArrayList<>();
        var result = CollectorLoadProfileApplier.apply(target, target, true, switched::add, committed::add);
        Assertions.assertTrue(result.applied());
        Assertions.assertEquals(List.of(target), switched);
        Assertions.assertEquals(List.of(target), committed);
    }

    @Test
    void applyShouldSkipSwitchAndCommitWhenProfileUnchanged() {
        CollectorLoadProfileState profile = profile(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"),
                true,
                true);
        List<CollectorLoadProfileState> switched = new ArrayList<>();
        List<CollectorLoadProfileState> committed = new ArrayList<>();

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                profile,
                profile,
                false,
                switched::add,
                committed::add);

        Assertions.assertFalse(result.changed());
        Assertions.assertFalse(result.applied());
        Assertions.assertFalse(result.rollbackAttempted());
        Assertions.assertTrue(switched.isEmpty());
        Assertions.assertTrue(committed.isEmpty());
    }

    @Test
    void applyShouldSwitchAndCommitTargetProfileWhenChanged() {
        CollectorLoadProfileState previous = profile(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                false,
                false);
        CollectorLoadProfileState target = profile(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"),
                true,
                true);
        List<CollectorLoadProfileState> switched = new ArrayList<>();
        List<CollectorLoadProfileState> committed = new ArrayList<>();

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                previous,
                target,
                false,
                switched::add,
                committed::add);

        Assertions.assertTrue(result.changed());
        Assertions.assertTrue(result.applied());
        Assertions.assertFalse(result.rollbackAttempted());
        Assertions.assertEquals(List.of(target), switched);
        Assertions.assertEquals(List.of(target), committed);
    }

    @Test
    void applyShouldRollbackPreviousProfileWhenTargetCommitFails() {
        CollectorLoadProfileState previous = profile(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                false,
                false);
        CollectorLoadProfileState target = profile(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"),
                true,
                true);
        RuntimeException commitFailure = new RuntimeException("baseline failed");
        List<CollectorLoadProfileState> switched = new ArrayList<>();
        List<CollectorLoadProfileState> committed = new ArrayList<>();

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                previous,
                target,
                false,
                switched::add,
                profile -> {
                    committed.add(profile);
                    if (profile.equals(target)) {
                        throw commitFailure;
                    }
                });

        Assertions.assertTrue(result.changed());
        Assertions.assertFalse(result.applied());
        Assertions.assertTrue(result.rollbackAttempted());
        Assertions.assertTrue(result.rollbackSucceeded());
        Assertions.assertSame(commitFailure, result.originalError());
        Assertions.assertEquals(List.of(target, previous), switched);
        Assertions.assertEquals(List.of(target, previous), committed);
    }

    @Test
    void applyShouldReportTargetSwitchFailureStage() {
        CollectorLoadProfileState previous = profile(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                false,
                false);
        CollectorLoadProfileState target = profile(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"),
                true,
                true);
        RuntimeException switchFailure = new RuntimeException("target switch failed");
        List<CollectorLoadProfileState> switched = new ArrayList<>();
        List<CollectorLoadProfileState> committed = new ArrayList<>();

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                previous,
                target,
                false,
                profile -> {
                    switched.add(profile);
                    if (profile.equals(target)) {
                        throw switchFailure;
                    }
                },
                committed::add);

        Assertions.assertFalse(result.applied());
        Assertions.assertTrue(result.rollbackSucceeded());
        Assertions.assertSame(switchFailure, result.originalError());
        Assertions.assertEquals(
                CollectorLoadProfileApplier.FailureStage.TARGET_SWITCH,
                result.originalFailureStage());
        Assertions.assertNull(result.rollbackFailureStage());
        Assertions.assertEquals(List.of(target, previous), switched);
        Assertions.assertEquals(List.of(previous), committed);
    }

    @Test
    void applyShouldReportRollbackSwitchFailureStageAfterTargetCommitFails() {
        CollectorLoadProfileState previous = profile(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                false,
                false);
        CollectorLoadProfileState target = profile(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"),
                true,
                true);
        RuntimeException commitFailure = new RuntimeException("target baseline failed");
        RuntimeException rollbackSwitchFailure = new RuntimeException("rollback switch failed");

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                previous,
                target,
                false,
                profile -> {
                    if (profile.equals(previous)) {
                        throw rollbackSwitchFailure;
                    }
                },
                profile -> {
                    if (profile.equals(target)) {
                        throw commitFailure;
                    }
                });

        Assertions.assertFalse(result.applied());
        Assertions.assertTrue(result.rollbackAttempted());
        Assertions.assertFalse(result.rollbackSucceeded());
        Assertions.assertSame(commitFailure, result.originalError());
        Assertions.assertSame(rollbackSwitchFailure, result.rollbackError());
        Assertions.assertEquals(
                CollectorLoadProfileApplier.FailureStage.TARGET_COMMIT,
                result.originalFailureStage());
        Assertions.assertEquals(
                CollectorLoadProfileApplier.FailureStage.ROLLBACK_SWITCH,
                result.rollbackFailureStage());
    }

    @Test
    void applyShouldReportRollbackCommitFailureStageAfterTargetSwitchFails() {
        CollectorLoadProfileState previous = profile(
                List.of("BTC-USDT", "ETH-USDT"),
                List.of("btcusdt", "ethusdt"),
                List.of("BTC-USDT", "ETH-USDT"),
                false,
                false);
        CollectorLoadProfileState target = profile(
                List.of("BTC-USDT"),
                List.of("btcusdt"),
                List.of("BTC-USDT"),
                true,
                true);
        RuntimeException switchFailure = new RuntimeException("target switch failed");
        RuntimeException rollbackCommitFailure = new RuntimeException("rollback baseline failed");

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                previous,
                target,
                false,
                profile -> {
                    if (profile.equals(target)) {
                        throw switchFailure;
                    }
                },
                profile -> {
                    if (profile.equals(previous)) {
                        throw rollbackCommitFailure;
                    }
                });

        Assertions.assertFalse(result.applied());
        Assertions.assertTrue(result.rollbackAttempted());
        Assertions.assertFalse(result.rollbackSucceeded());
        Assertions.assertSame(switchFailure, result.originalError());
        Assertions.assertSame(rollbackCommitFailure, result.rollbackError());
        Assertions.assertEquals(
                CollectorLoadProfileApplier.FailureStage.TARGET_SWITCH,
                result.originalFailureStage());
        Assertions.assertEquals(
                CollectorLoadProfileApplier.FailureStage.ROLLBACK_COMMIT,
                result.rollbackFailureStage());
    }

    private static CollectorLoadProfileState profile(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols,
            boolean loadSheddingActive,
            boolean ingressLoadSheddingActive) {
        return new CollectorLoadProfileState(
                okxSymbols,
                binanceSymbols,
                bybitSymbols,
                loadSheddingActive,
                ingressLoadSheddingActive);
    }
}
