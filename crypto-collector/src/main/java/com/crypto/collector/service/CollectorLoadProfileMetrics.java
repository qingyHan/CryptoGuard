package com.crypto.collector.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class CollectorLoadProfileMetrics {

    private static final String APPLY_COUNTER = "collector.load_profile.apply";
    private static final String FAILURE_COUNTER = "collector.load_profile.failure";
    private static final String REMEDIATION_READ_FAILURE_COUNTER = "collector.remediation.read.failures";
    private final MeterRegistry meterRegistry;
    private final Counter remediationReadFailures;
    private final AtomicReference<RuntimeSnapshot> runtimeSnapshot =
            new AtomicReference<>(RuntimeSnapshot.initial());

    public CollectorLoadProfileMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.remediationReadFailures = meterRegistry == null ? null : Counter.builder(REMEDIATION_READ_FAILURE_COUNTER)
                .description("Collector control reads that could not be confirmed")
                .register(meterRegistry);
    }

    static CollectorLoadProfileMetrics noop() {
        return new CollectorLoadProfileMetrics(null);
    }

    void record(CollectorLoadProfileApplier.ApplyResult result) {
        if (result == null) {
            return;
        }
        String outcome = outcome(result);
        runtimeSnapshot.set(RuntimeSnapshot.from(result, outcome, System.currentTimeMillis()));
        if (meterRegistry == null) {
            return;
        }
        recordApplyOutcome(outcome);
        recordFailureStage(result.originalFailureStage(), "original");
        recordFailureStage(result.rollbackFailureStage(), "rollback");
    }

    RuntimeSnapshot snapshot() {
        return runtimeSnapshot.get();
    }

    void beginApplication() {
        runtimeSnapshot.set(new RuntimeSnapshot("applying", false, false, "", "", System.currentTimeMillis()));
    }

    void resetRuntime() {
        runtimeSnapshot.set(RuntimeSnapshot.initial());
    }

    void recordRemediationReadFailure() {
        if (remediationReadFailures != null) remediationReadFailures.increment();
    }

    private void recordApplyOutcome(String outcome) {
        Counter.builder(APPLY_COUNTER)
                .description("Collector load profile apply outcomes")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }

    private void recordFailureStage(
            CollectorLoadProfileApplier.FailureStage stage,
            String phase) {
        if (stage == null) {
            return;
        }
        Counter.builder(FAILURE_COUNTER)
                .description("Collector load profile failure stages")
                .tag("stage", stage.name().toLowerCase(Locale.ROOT))
                .tag("phase", phase)
                .register(meterRegistry)
                .increment();
    }

    private static String outcome(CollectorLoadProfileApplier.ApplyResult result) {
        if (!result.changed()) {
            return "unchanged";
        }
        if (result.applied()) {
            return "applied";
        }
        if (result.rollbackAttempted() && result.rollbackSucceeded()) {
            return "rolled_back";
        }
        if (result.rollbackAttempted()) {
            return "rollback_failed";
        }
        return "failed";
    }

    record RuntimeSnapshot(
            String outcome,
            boolean runtimeConsistent,
            boolean desiredApplied,
            String originalFailureStage,
            String rollbackFailureStage,
            long observedAt) {

        private static RuntimeSnapshot initial() {
            return new RuntimeSnapshot("never_applied", true, false, "", "", 0L);
        }

        private static RuntimeSnapshot from(
                CollectorLoadProfileApplier.ApplyResult result,
                String outcome,
                long observedAt) {
            return new RuntimeSnapshot(
                    outcome,
                    !result.changed() || result.applied() || (result.rollbackAttempted() && result.rollbackSucceeded()),
                    !result.changed() || result.applied(),
                    stageName(result.originalFailureStage()),
                    stageName(result.rollbackFailureStage()),
                    observedAt);
        }

        Map<String, Object> toMap() {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("outcome", outcome);
            value.put("runtimeConsistent", runtimeConsistent);
            value.put("desiredApplied", desiredApplied);
            value.put("originalFailureStage", originalFailureStage);
            value.put("rollbackFailureStage", rollbackFailureStage);
            value.put("observedAt", observedAt);
            return Map.copyOf(value);
        }

        private static String stageName(CollectorLoadProfileApplier.FailureStage stage) {
            return stage == null ? "" : stage.name().toLowerCase(Locale.ROOT);
        }
    }
}
