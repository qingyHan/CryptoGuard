package com.crypto.api.service;

import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Python 持有诊断规则；Java 负责调用、响应约束和诚实失败。
 */
@Slf4j
@Service
public class DqDiagnosisService {

    private static final Set<String> ALLOWED_CAUSES =
            Set.of("clock_skew", "latency_spike", "seq_gap", "low_dq_score", "invalid_payload", "unknown");
    private static final Set<String> ALLOWED_ACTIONS =
            Set.of("quarantine", "throttle", "warn", "ignore");

    private static final String SIDECAR_PATH = "/api/cognition/dq/diagnose";
    private final CognitionSidecarGateway sidecarGateway;
    private final CognitionSidecarOutcomeRecorder outcomeRecorder;

    public DqDiagnosisService(
            CognitionSidecarGateway sidecarGateway,
            CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this.sidecarGateway = sidecarGateway;
        this.outcomeRecorder = outcomeRecorder;
    }

    public DqDiagnoseResponse diagnose(DqDiagnoseRequest request) {
        DqDiagnoseResponse response;
        try {
            response = sidecarGateway.post(SIDECAR_PATH, request, DqDiagnoseResponse.class);
        } catch (RuntimeException failure) {
            CognitionDiagnosisException rejected = CognitionDiagnosisException.fromSidecarFailure(failure);
            record(CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                    !sidecarGateway.isEnabled() ? CognitionSidecarOutcomeRecorder.Reason.DISABLED
                            : rejected.failure() == CognitionDiagnosisException.Failure.INPUT_REJECTED
                                    ? CognitionSidecarOutcomeRecorder.Reason.PRECONDITION_FAILED
                                    : CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
            log.warn("Python 数据质量诊断调用失败: failureType={}", failure.getClass().getSimpleName());
            throw rejected;
        }
        if (!isValid(response)) {
            record(CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                    CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
            throw new CognitionDiagnosisException(CognitionDiagnosisException.Failure.INVALID_RESPONSE);
        }
        CognitionSidecarOutcomeRecorder.ExecutionPath path =
                CognitionSidecarOutcomeRecorder.ExecutionPath.valueOf(response.getExecutionPath());
        record(path, path == CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR
                ? CognitionSidecarOutcomeRecorder.Reason.NONE : CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
        return response;
    }

    private void record(
            CognitionSidecarOutcomeRecorder.ExecutionPath executionPath,
            CognitionSidecarOutcomeRecorder.Reason reason) {
        outcomeRecorder.record(
                CognitionSidecarOutcomeRecorder.Capability.DQ_DIAGNOSE,
                executionPath,
                reason);
    }

    private static boolean isValid(DqDiagnoseResponse response) {
        return response != null
                && response.getCause() != null && ALLOWED_CAUSES.contains(response.getCause())
                && response.getSuggestedAction() != null && ALLOWED_ACTIONS.contains(response.getSuggestedAction())
                && response.getConfidence() != null
                && response.getConfidence() >= 0.0f && response.getConfidence() <= 1.0f
                && response.getReason() != null && !response.getReason().isBlank()
                && response.getReason().length() <= 1000
                && (CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR.name().equals(response.getExecutionPath())
                        || (CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK.name().equals(response.getExecutionPath())
                                && response.getDegradedReason() != null && !response.getDegradedReason().isBlank()
                                && response.getDegradedReason().length() <= 256));
    }
}
