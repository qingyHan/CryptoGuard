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
                if ("DETERMINISTIC_FALLBACK".equals(response.getExecutionPath())) {
                    response.setExecutionPath("DETERMINISTIC_FALLBACK");
                    if (response.getDegradedReason() == null || response.getDegradedReason().isBlank()) {
                        response.setDegradedReason("sidecar_deterministic_fallback");
                    }
                    record(
                            CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                            CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
                    log.info("Python Sidecar 数据质量诊断返回确定性规则降级: cause={}, reason={}",
                            response.getCause(), response.getDegradedReason());
                } else {
                    response.setExecutionPath("SIDECAR");
                    response.setDegradedReason(null);
                    record(
                            CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                            CognitionSidecarOutcomeRecorder.Reason.NONE);
                    log.info("Python Sidecar 数据质量诊断成功: cause={}, confidence={}",
                            response.getCause(), response.getConfidence());
                }
                return response;
            }
            record(
                    CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                    CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
            log.warn("Sidecar 诊断响应不满足受控枚举或置信度约束，使用规则引擎降级");
            return deterministicFallback(request, "invalid_sidecar_response");
        } catch (Exception e) {
            boolean enabled = sidecarGateway.isEnabled();
            record(
                    CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                    enabled
                            ? CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED
                            : CognitionSidecarOutcomeRecorder.Reason.DISABLED);
            log.warn("Sidecar 数据质量诊断失败，使用规则引擎降级: reason={}", exceptionType(e));
            return deterministicFallback(
                    request,
                    enabled ? "sidecar_call_failed:" + exceptionType(e) : "sidecar_disabled");
        }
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

    private static DqDiagnoseResponse deterministicFallback(DqDiagnoseRequest request, String degradedReason) {
        DqDiagnoseResponse response = new DqDiagnoseResponse();
        int invalidPayload = Math.max(0, request.getInvalidPayloadCount());
        int lowDqScore = Math.max(0, request.getLowDqScoreCount());
        int clockSkew = Math.max(0, request.getClockSkewCount());
        int latencySpike = Math.max(0, request.getLatencySpikeCount());
        int seqGap = Math.max(0, request.getSeqGapCount());
        int maxCount = Math.max(invalidPayload,
                Math.max(lowDqScore, Math.max(clockSkew, Math.max(latencySpike, seqGap))));
        if (maxCount <= 0) {
            populate(response, "unknown", 0.50f, "ignore",
                    "规则自愈退避防线：未识别出明显的数据异常特征模式。", degradedReason);
        } else if (invalidPayload == maxCount) {
            populate(response, "invalid_payload", 0.95f, "quarantine",
                    "规则自愈退避防线：检测到字段或时间戳不合法的数据。", degradedReason);
        } else if (lowDqScore == maxCount) {
            populate(response, "low_dq_score", 0.85f, "quarantine",
                    "规则自愈退避防线：检测到质量评分低于准入阈值的数据。", degradedReason);
        } else if (clockSkew == maxCount) {
            populate(response, "clock_skew", 0.90f, "throttle",
                    "规则自愈退避防线：检测到大量时钟偏置异常 (clock_skew)。", degradedReason);
        } else if (latencySpike == maxCount) {
            populate(response, "latency_spike", 0.85f, "warn",
                    "规则自愈退避防线：检测到网络延迟异常 (latency_spike)。", degradedReason);
        } else {
            populate(response, "seq_gap", 0.80f, "quarantine",
                    "规则自愈退避防线：检测到序列递增不连续异常 (seq_gap)。", degradedReason);
        }
        return response;
    }

    private static void populate(
            DqDiagnoseResponse response,
            String cause,
            float confidence,
            String action,
            String reason,
            String degradedReason) {
        response.setCause(cause);
        response.setConfidence(confidence);
        response.setSuggestedAction(action);
        response.setReason(reason);
        response.setExecutionPath("DETERMINISTIC_FALLBACK");
        response.setDegradedReason(degradedReason);
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
