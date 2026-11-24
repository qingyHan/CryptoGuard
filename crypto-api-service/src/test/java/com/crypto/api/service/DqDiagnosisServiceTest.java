package com.crypto.api.service;

import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DqDiagnosisServiceTest {

    @Test
    void invalidLlmVocabularyMustFallBackToControlledDiagnosis() {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        CognitionSidecarOutcomeRecorder outcomeRecorder = mock(CognitionSidecarOutcomeRecorder.class);
        DqDiagnoseResponse invalidResponse = new DqDiagnoseResponse();
        invalidResponse.setCause("restart_everything");
        invalidResponse.setConfidence(4.2f);
        invalidResponse.setSuggestedAction("delete_cluster");
        invalidResponse.setReason("unsafe output");
        when(gateway.post(any(), any(), any())).thenReturn(invalidResponse);

        DqDiagnoseRequest request = new DqDiagnoseRequest();
        request.setClockSkewCount(1);
        DqDiagnoseResponse response = new DqDiagnosisService(gateway, outcomeRecorder).diagnose(request);

        assertEquals("clock_skew", response.getCause());
        assertEquals(0.90f, response.getConfidence());
        assertEquals("throttle", response.getSuggestedAction());
        org.mockito.Mockito.verify(outcomeRecorder).record(
                CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
    }

    @Test
    void invalidPayloadMustBeDiagnosedFromProducerReasonCategory() {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        CognitionSidecarOutcomeRecorder outcomeRecorder = mock(CognitionSidecarOutcomeRecorder.class);
        when(gateway.post(any(), any(), any())).thenThrow(new IllegalStateException("sidecar unavailable"));

        DqDiagnoseRequest request = new DqDiagnoseRequest();
        request.setInvalidPayloadCount(4);
        request.setLowDqScoreCount(1);

        DqDiagnoseResponse response = new DqDiagnosisService(gateway, outcomeRecorder).diagnose(request);

        assertEquals("invalid_payload", response.getCause());
        assertEquals(0.95f, response.getConfidence());
        assertEquals("quarantine", response.getSuggestedAction());
        assertEquals("DETERMINISTIC_FALLBACK", response.getExecutionPath());
    }

    @Test
    void dominantCountAndSidecarDeterministicFallbackAreHandledConsistently() {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        CognitionSidecarOutcomeRecorder outcomeRecorder = mock(CognitionSidecarOutcomeRecorder.class);
        when(gateway.post(any(), any(), any())).thenThrow(new IllegalStateException("sidecar unavailable"));

        DqDiagnoseRequest dominantLowDq = new DqDiagnoseRequest();
        dominantLowDq.setInvalidPayloadCount(1);
        dominantLowDq.setLowDqScoreCount(99);
        DqDiagnoseResponse fallback = new DqDiagnosisService(gateway, outcomeRecorder).diagnose(dominantLowDq);
        assertEquals("low_dq_score", fallback.getCause());
        assertEquals("quarantine", fallback.getSuggestedAction());

        DqDiagnoseResponse sidecarFallback = new DqDiagnoseResponse();
        sidecarFallback.setCause("latency_spike");
        sidecarFallback.setConfidence(0.85f);
        sidecarFallback.setSuggestedAction("warn");
        sidecarFallback.setReason("确定性规则降级");
        sidecarFallback.setExecutionPath("DETERMINISTIC_FALLBACK");
        sidecarFallback.setDegradedReason("LlmUnavailableError");
        CognitionSidecarGateway fallbackGateway = mock(CognitionSidecarGateway.class);
        CognitionSidecarOutcomeRecorder fallbackRecorder = mock(CognitionSidecarOutcomeRecorder.class);
        when(fallbackGateway.post(any(), any(), any())).thenReturn(sidecarFallback);

        DqDiagnoseResponse fromSidecar = new DqDiagnosisService(fallbackGateway, fallbackRecorder)
                .diagnose(dominantLowDq);
        assertEquals("DETERMINISTIC_FALLBACK", fromSidecar.getExecutionPath());
        assertEquals("LlmUnavailableError", fromSidecar.getDegradedReason());
        org.mockito.Mockito.verify(fallbackRecorder).record(
                CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
    }
}
