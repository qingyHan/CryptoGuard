package com.crypto.collector.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class CollectorLoadProfileMetricsTest {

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
    }
}
