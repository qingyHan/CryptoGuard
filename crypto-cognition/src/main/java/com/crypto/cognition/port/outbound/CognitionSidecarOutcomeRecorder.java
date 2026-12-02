package com.crypto.cognition.port.outbound;

/**
 * 记录认知能力调用 Sidecar 后的最终执行路径。
 *
 * <p>领域服务只依赖受控枚举，不依赖具体指标框架；实现方必须保持标签低基数，
 * 且不得把用户、会话、告警或异常消息写入标签。</p>
 */
public interface CognitionSidecarOutcomeRecorder {

    void record(Capability capability, ExecutionPath executionPath, Reason reason);

    default void recordEvidenceSourceDegraded(String source, String status) {
    }

    enum Capability {
        WHY_ANALYSIS("why_analysis"),
        CEP_COMPILE("cep_compile"),
        DQ_DIAGNOSE("dq_diagnose"),
        OPS_DIAGNOSE("ops_diagnose"),
        MONTHLY_REVIEW("monthly_review"),
        REPORT_AGGREGATE("report_aggregate");

        private final String tagValue;

        Capability(String tagValue) {
            this.tagValue = tagValue;
        }

        public String tagValue() {
            return tagValue;
        }
    }

    enum ExecutionPath {
        SIDECAR("sidecar"),
        DETERMINISTIC_FALLBACK("deterministic_fallback"),
        FAILED("failed");

        private final String tagValue;

        ExecutionPath(String tagValue) {
            this.tagValue = tagValue;
        }

        public String tagValue() {
            return tagValue;
        }
    }

    enum Reason {
        NONE("none"),
        DISABLED("disabled"),
        CALL_FAILED("call_failed"),
        INVALID_RESPONSE("invalid_response"),
        PRECONDITION_FAILED("precondition_failed");

        private final String tagValue;

        Reason(String tagValue) {
            this.tagValue = tagValue;
        }

        public String tagValue() {
            return tagValue;
        }
    }
}
