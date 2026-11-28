package com.crypto.api.service;

import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DqDiagnosisServiceTest {
    private final CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
    private final CognitionSidecarOutcomeRecorder recorder = mock(CognitionSidecarOutcomeRecorder.class);
    private final DqDiagnosisService service = new DqDiagnosisService(gateway, recorder);

    private DqDiagnoseResponse result() {
        var response = new DqDiagnoseResponse();
        response.setCause("unknown");
        response.setConfidence(0.0f);
        response.setSuggestedAction("ignore");
        response.setReason("没有可判定的异常证据");
        response.setExecutionPath("DETERMINISTIC_FALLBACK");
        response.setDegradedReason("LlmUnavailableError");
        return response;
    }

    @Test
    void pythonOwnsDominantCountsAndFallbackConfidenceWithoutJavaRecomputation() {
        var response = result();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        var input = new DqDiagnoseRequest();
        input.setInvalidPayloadCount(1);
        input.setLowDqScoreCount(99);
        assertSame(response, service.diagnose(input));
        assertEquals(0.0f, response.getConfidence());
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sidecarUnavailableCannotTurnIntoAJavaDiagnosis(boolean enabled) {
        when(gateway.isEnabled()).thenReturn(enabled);
        when(gateway.post(any(), any(), any())).thenThrow(new IllegalStateException("synthetic private upstream"));
        var failure = assertThrows(CognitionDiagnosisException.class, () -> service.diagnose(new DqDiagnoseRequest()));
        assertEquals(CognitionDiagnosisException.Failure.UNAVAILABLE, failure.failure());
        assertFalse(failure.getMessage().contains("private upstream"));
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                enabled ? CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED : CognitionSidecarOutcomeRecorder.Reason.DISABLED);
    }

    @Test
    void invalidVocabularyMustFailInsteadOfManufacturingAControlledDiagnosis() {
        var response = result();
        response.setCause("restart_everything");
        response.setConfidence(4.2f);
        response.setSuggestedAction("delete_cluster");
        when(gateway.post(any(), any(), any())).thenReturn(response);
        var failure = assertThrows(CognitionDiagnosisException.class, () -> service.diagnose(new DqDiagnoseRequest()));
        assertEquals(CognitionDiagnosisException.Failure.INVALID_RESPONSE, failure.failure());
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED, CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
    }

    @Test
    void missingConfidenceCannotDeserializeAsSuccessfulZero() throws Exception {
        var response = new ObjectMapper().readValue("""
                {"cause":"unknown","suggestedAction":"ignore","reason":"none","executionPath":"SIDECAR"}
                """, DqDiagnoseResponse.class);
        assertNull(response.getConfidence());
        when(gateway.post(any(), any(), any())).thenReturn(response);
        assertEquals(CognitionDiagnosisException.Failure.INVALID_RESPONSE,
                assertThrows(CognitionDiagnosisException.class, () -> service.diagnose(new DqDiagnoseRequest())).failure());
    }

    @Test
    void sidecarInputRejectionRemainsAnInputFailure() {
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(any(), any(), any())).thenThrow(new CognitionSidecarGateway.SidecarCallException(
                "/api/cognition/dq/diagnose", 422, "synthetic private rejection", null));
        assertEquals(CognitionDiagnosisException.Failure.INPUT_REJECTED,
                assertThrows(CognitionDiagnosisException.class, () -> service.diagnose(new DqDiagnoseRequest())).failure());
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED, CognitionSidecarOutcomeRecorder.Reason.PRECONDITION_FAILED);
    }
}
