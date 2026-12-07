package com.crypto.api.cognition.outbound;

import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 将认知能力的执行路径与独立归档降级投影为低基数 Micrometer 指标。
 */
@Component
@Slf4j
public class CognitionSidecarOutcomeMetrics implements CognitionSidecarOutcomeRecorder {

    static final String METRIC_NAME = "cognition.sidecar.semantic.outcomes";
    static final String OPS_ARCHIVE_METRIC_NAME = "cognition.ops.archive.degraded";

    private final MeterRegistry meterRegistry;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "MeterRegistry 是由 Spring 管理并按设计共享的线程安全指标基础设施")
    public CognitionSidecarOutcomeMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        // 先暴露零值，让首次单次丢档也可在抓取后被 increase 告警识别。
        for (OpsArchiveDegradation reason : OpsArchiveDegradation.values()) {
            try {
                opsArchiveCounter(reason);
            } catch (RuntimeException exception) {
                log.warn("Ops 归档指标注册失败: reason={}, failureType={}",
                        reason.tagValue(), exception.getClass().getSimpleName());
            }
        }
    }

    @Override
    public void recordOpsArchiveDegraded(OpsArchiveDegradation reason) {
        try {
            opsArchiveCounter(reason).increment();
        } catch (RuntimeException exception) {
            log.warn("Ops 归档降级指标记录失败: reason={}, failureType={}",
                    reason.tagValue(), exception.getClass().getSimpleName());
        }
    }

    private Counter opsArchiveCounter(OpsArchiveDegradation reason) {
        return meterRegistry.counter(OPS_ARCHIVE_METRIC_NAME, "reason", reason.tagValue());
    }

    @Override
    public void record(Capability capability, ExecutionPath executionPath, Reason reason) {
        try {
            meterRegistry.counter(
                    METRIC_NAME,
                    "capability", capability.tagValue(),
                    "execution", executionPath.tagValue(),
                    "reason", reason.tagValue()).increment();
        } catch (RuntimeException exception) {
            // 指标故障不能改变认知能力的成功、降级或失败语义。
            log.warn("Sidecar 语义结果指标记录失败: capability={}, failureType={}",
                    capability.tagValue(), exception.getClass().getSimpleName());
        }
    }

    @Override
    public void recordEvidenceSourceDegraded(String source, String status) {
        try {
            meterRegistry.counter(
                    "cognition.evidence.source.degraded",
                    "source", source == null ? "UNKNOWN" : source,
                    "status", status == null ? "UNAVAILABLE" : status).increment();
        } catch (RuntimeException exception) {
            log.warn("证据源降级指标记录失败: source={}, failureType={}",
                    source, exception.getClass().getSimpleName());
        }
    }
}
