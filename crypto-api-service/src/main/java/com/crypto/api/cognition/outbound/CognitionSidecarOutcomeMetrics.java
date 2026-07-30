package com.crypto.api.cognition.outbound;

import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 将认知能力的最终执行路径投影为低基数 Micrometer 指标。
 */
@Component
@Slf4j
public class CognitionSidecarOutcomeMetrics implements CognitionSidecarOutcomeRecorder {

    static final String METRIC_NAME = "cognition.sidecar.semantic.outcomes";

    private final MeterRegistry meterRegistry;

    public CognitionSidecarOutcomeMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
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
}
