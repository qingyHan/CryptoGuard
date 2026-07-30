package com.crypto.api.cognition.outbound;

import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CognitionSidecarOutcomeMetricsTest {

    @Test
    void shouldExposeOnlyControlledLowCardinalityTags() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        CognitionSidecarOutcomeMetrics metrics = new CognitionSidecarOutcomeMetrics(meterRegistry);

        metrics.record(
                CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);

        assertEquals(
                1.0d,
                meterRegistry.counter(
                        CognitionSidecarOutcomeMetrics.METRIC_NAME,
                        "capability", "dq_diagnose",
                        "execution", "deterministic_fallback",
                        "reason", "invalid_response").count());
    }
}
