package com.crypto.api.service;

import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * 负责数据质量诊断的跨运行时调用、响应约束与确定性降级。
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
        try {
            DqDiagnoseResponse response = sidecarGateway.post(
                    SIDECAR_PATH,
                    request,
                    DqDiagnoseResponse.class);
            if (isValid(response)) {
                record(
                        CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                        CognitionSidecarOutcomeRecorder.Reason.NONE);
                log.info("Python Sidecar 数据质量诊断成功: cause={}, confidence={}",
                        response.getCause(), response.getConfidence());
                return response;
            }
            record(
                    CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                    CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
            log.warn("Sidecar 诊断响应不满足受控枚举或置信度约束，使用规则引擎降级");
        } catch (Exception e) {
            record(
                    CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                    sidecarGateway.isEnabled()
                            ? CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED
                            : CognitionSidecarOutcomeRecorder.Reason.DISABLED);
            log.warn("Sidecar 数据质量诊断失败，使用规则引擎降级: reason={}", exceptionType(e));
        }
        return deterministicFallback(request);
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
                && ALLOWED_CAUSES.contains(response.getCause())
                && ALLOWED_ACTIONS.contains(response.getSuggestedAction())
                && response.getConfidence() >= 0.0f
                && response.getConfidence() <= 1.0f
                && response.getReason() != null
                && !response.getReason().isBlank();
    }

    private static DqDiagnoseResponse deterministicFallback(DqDiagnoseRequest request) {
        DqDiagnoseResponse response = new DqDiagnoseResponse();
        if (request.getInvalidPayloadCount() > 0
                && request.getInvalidPayloadCount() >= request.getLowDqScoreCount()
                && request.getInvalidPayloadCount() >= request.getClockSkewCount()
                && request.getInvalidPayloadCount() >= request.getLatencySpikeCount()
                && request.getInvalidPayloadCount() >= request.getSeqGapCount()) {
            populate(response, "invalid_payload", 0.95f, "quarantine",
                    "规则自愈退避防线：检测到字段或时间戳不合法的数据。");
        } else if (request.getLowDqScoreCount() > 0
                && request.getLowDqScoreCount() >= request.getClockSkewCount()
                && request.getLowDqScoreCount() >= request.getLatencySpikeCount()
                && request.getLowDqScoreCount() >= request.getSeqGapCount()) {
            populate(response, "low_dq_score", 0.85f, "quarantine",
                    "规则自愈退避防线：检测到质量评分低于准入阈值的数据。");
        } else if (request.getClockSkewCount() > 0
                && request.getClockSkewCount() >= request.getLatencySpikeCount()
                && request.getClockSkewCount() >= request.getSeqGapCount()) {
            populate(response, "clock_skew", 0.90f, "throttle",
                    "规则自愈退避防线：检测到大量时钟偏置异常 (clock_skew)。");
        } else if (request.getLatencySpikeCount() > 0
                && request.getLatencySpikeCount() >= request.getClockSkewCount()
                && request.getLatencySpikeCount() >= request.getSeqGapCount()) {
            populate(response, "latency_spike", 0.85f, "warn",
                    "规则自愈退避防线：检测到网络延迟异常 (latency_spike)。");
        } else if (request.getSeqGapCount() > 0
                && request.getSeqGapCount() >= request.getClockSkewCount()
                && request.getSeqGapCount() >= request.getLatencySpikeCount()) {
            populate(response, "seq_gap", 0.80f, "quarantine",
                    "规则自愈退避防线：检测到序列递增不连续异常 (seq_gap)。");
        } else {
            populate(response, "unknown", 0.50f, "ignore",
                    "规则自愈退避防线：未识别出明显的数据异常特征模式。");
        }
        return response;
    }

    private static void populate(
            DqDiagnoseResponse response,
            String cause,
            float confidence,
            String action,
            String reason) {
        response.setCause(cause);
        response.setConfidence(confidence);
        response.setSuggestedAction(action);
        response.setReason(reason);
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
