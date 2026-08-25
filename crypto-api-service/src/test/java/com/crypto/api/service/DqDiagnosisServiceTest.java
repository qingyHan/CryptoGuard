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
    }
}
