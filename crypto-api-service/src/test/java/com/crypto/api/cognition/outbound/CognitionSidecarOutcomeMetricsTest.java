package com.crypto.api.cognition.outbound;

import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CognitionSidecarOutcomeMetricsTest {

    @Test
    void archiveFailuresHavePreRegisteredReasonsAndStayIndependentOfDiagnosticOutcomes() {
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var metrics = new CognitionSidecarOutcomeMetrics(registry);
        assertTrue(registry.scrape().contains("cognition_ops_archive_degraded_total{reason=\"write_failed\"} 0.0"));
        for (var reason : CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.values()) {
            var counter = registry.get(CognitionSidecarOutcomeMetrics.OPS_ARCHIVE_METRIC_NAME)
                    .tag("reason", reason.tagValue()).counter();
            assertEquals(0.0, counter.count());
            assertEquals(Set.of("reason"), counter.getId().getTags().stream()
                    .map(tag -> tag.getKey()).collect(Collectors.toSet()));
            metrics.recordOpsArchiveDegraded(reason);
            assertEquals(1.0, counter.count());
        }
        assertEquals(3, registry.getMeters().size());
        metrics.record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR, CognitionSidecarOutcomeRecorder.Reason.NONE);
        assertEquals(1.0, registry.get(CognitionSidecarOutcomeMetrics.METRIC_NAME)
                .tag("execution", "sidecar").counter().count());
        assertEquals(4, registry.getMeters().size());
    }

    @Test
    void archiveMetricBackendFailuresCannotEscapeIntoDiagnosis() {
        var registry = mock(MeterRegistry.class);
        when(registry.counter(anyString(), any(String[].class))).thenThrow(new IllegalStateException("synthetic meter failure"));
        var metrics = assertDoesNotThrow(() -> new CognitionSidecarOutcomeMetrics(registry));
        assertDoesNotThrow(() -> metrics.recordOpsArchiveDegraded(
                CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.WRITE_FAILED));
    }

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
