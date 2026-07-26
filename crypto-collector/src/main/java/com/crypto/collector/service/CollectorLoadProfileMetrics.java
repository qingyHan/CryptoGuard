package com.crypto.collector.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.util.Locale;

@Service
public class CollectorLoadProfileMetrics {

    private static final String APPLY_COUNTER = "collector.load_profile.apply";
    private static final String FAILURE_COUNTER = "collector.load_profile.failure";
    private final MeterRegistry meterRegistry;

    public CollectorLoadProfileMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    static CollectorLoadProfileMetrics noop() {
        return new CollectorLoadProfileMetrics(null);
    }

    void record(CollectorLoadProfileApplier.ApplyResult result) {
        if (meterRegistry == null || result == null) {
            return;
        }
        recordApplyOutcome(outcome(result));
        recordFailureStage(result.originalFailureStage(), "original");
        recordFailureStage(result.rollbackFailureStage(), "rollback");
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
}
