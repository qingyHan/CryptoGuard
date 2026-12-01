package com.crypto.collector.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class CollectorLoadProfileMetricsTest {

    @Test
    void remediationReadFailuresAreRegisteredBeforeTheFirstFailureAndCountEachFailure() {
        var registry = new SimpleMeterRegistry();
        var metrics = new CollectorLoadProfileMetrics(registry);
        Assertions.assertEquals(0.0d, registry.get("collector.remediation.read.failures").counter().count());
        metrics.recordRemediationReadFailure();
        Assertions.assertEquals(1.0d, registry.get("collector.remediation.read.failures").counter().count());
    }

    @Test
    void recordShouldExposeApplyOutcomeAndFailureStageCounters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CollectorLoadProfileMetrics metrics = new CollectorLoadProfileMetrics(registry);
        CollectorLoadProfileApplier.ApplyResult result = new CollectorLoadProfileApplier.ApplyResult(
                true,
                false,
                true,
                false,
                new IllegalStateException("target baseline failed"),
                new IllegalStateException("rollback rebuild failed"),
                CollectorLoadProfileApplier.FailureStage.TARGET_COMMIT,
                CollectorLoadProfileApplier.FailureStage.ROLLBACK_SWITCH);

        metrics.record(result);

        Assertions.assertEquals(
                1.0,
                registry.counter("collector.load_profile.apply", "outcome", "rollback_failed").count());
        Assertions.assertEquals(
                1.0,
                registry.counter(
                        "collector.load_profile.failure",
                        "stage",
                        "target_commit",
                        "phase",
                        "original").count());
        Assertions.assertEquals(
                1.0,
                registry.counter(
                        "collector.load_profile.failure",
                        "stage",
                        "rollback_switch",
                        "phase",
                        "rollback").count());

        CollectorLoadProfileMetrics.RuntimeSnapshot snapshot = metrics.snapshot();
        Assertions.assertEquals("rollback_failed", snapshot.outcome());
        Assertions.assertFalse(snapshot.runtimeConsistent());
        Assertions.assertEquals("target_commit", snapshot.originalFailureStage());
        Assertions.assertEquals("rollback_switch", snapshot.rollbackFailureStage());
        Assertions.assertTrue(snapshot.observedAt() > 0L);
    }

    @Test
    void successfulRollbackShouldRestoreConsistentRuntimeStatus() {
        CollectorLoadProfileMetrics metrics = CollectorLoadProfileMetrics.noop();

        metrics.record(new CollectorLoadProfileApplier.ApplyResult(
                true,
                false,
                true,
                true,
                new IllegalStateException("target switch failed"),
                null,
                CollectorLoadProfileApplier.FailureStage.TARGET_SWITCH,
                null));

        CollectorLoadProfileMetrics.RuntimeSnapshot snapshot = metrics.snapshot();
        Assertions.assertEquals("rolled_back", snapshot.outcome());
        Assertions.assertTrue(snapshot.runtimeConsistent());
        Assertions.assertFalse(snapshot.desiredApplied());
        Assertions.assertEquals("target_switch", snapshot.originalFailureStage());
        Assertions.assertEquals("", snapshot.rollbackFailureStage());
    }

    @Test
    void laterSuccessfulApplyShouldClearPreviousInconsistentRuntimeStatus() {
        CollectorLoadProfileMetrics metrics = CollectorLoadProfileMetrics.noop();
        metrics.record(new CollectorLoadProfileApplier.ApplyResult(
                true,
                false,
                true,
                false,
                new IllegalStateException("target commit failed"),
                new IllegalStateException("rollback switch failed"),
                CollectorLoadProfileApplier.FailureStage.TARGET_COMMIT,
                CollectorLoadProfileApplier.FailureStage.ROLLBACK_SWITCH));

        metrics.record(new CollectorLoadProfileApplier.ApplyResult(
                true, true, false, false, null, null, null, null));

        CollectorLoadProfileMetrics.RuntimeSnapshot snapshot = metrics.snapshot();
        Assertions.assertEquals("applied", snapshot.outcome());
        Assertions.assertTrue(snapshot.runtimeConsistent());
        Assertions.assertTrue(snapshot.desiredApplied());
        Assertions.assertEquals("", snapshot.originalFailureStage());
        Assertions.assertEquals("", snapshot.rollbackFailureStage());
    }

    @Test
    void aNewRuntimeCannotInheritThePreviousSuccessfulApplication() {
        var metrics = CollectorLoadProfileMetrics.noop();
        metrics.record(new CollectorLoadProfileApplier.ApplyResult(true, true, false, false, null, null, null, null));
        metrics.resetRuntime();
        Assertions.assertEquals("never_applied", metrics.snapshot().outcome());
        Assertions.assertFalse(metrics.snapshot().desiredApplied());
        metrics.beginApplication();
        Assertions.assertEquals("applying", metrics.snapshot().outcome());
        Assertions.assertFalse(metrics.snapshot().runtimeConsistent());
        Assertions.assertFalse(metrics.snapshot().desiredApplied());
    }
}
