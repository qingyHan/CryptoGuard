package com.crypto.cognition.ops;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.port.outbound.OpsRuntimeEvidenceProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Ops 故障诊断服务。
 *
 * <p>提供全自动的系统级故障诊断与修复建议生成：
 * 1. 采集当前主机的 JVM 内存占用、堆占比及系统物理内存与 CPU 负载；
 * 2. 读取部署产物版本、构建时间和当前进程身份；
 * 3. 把受限运行证据交给 Python Sidecar 生成诊断，失败时执行确定性规则降级；
 * 4. 异步持久化诊断结果至 ClickHouse (ReplacingMergeTree)。</p>
 *
 */
@Slf4j
@Service
public class OpsCopilotService {

    private static final String SIDECAR_PATH = "/api/cognition/ops/diagnose";
    private final CognitionSidecarGateway sidecarGateway;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ObjectMapper objectMapper;
    private final OpsRuntimeEvidenceProvider runtimeEvidenceProvider;
    private final CognitionSidecarOutcomeRecorder outcomeRecorder;
    private final Executor asyncExecutor;

    @Autowired
    public OpsCopilotService(
            CognitionSidecarGateway sidecarGateway,
            @Autowired(required = false) @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            OpsRuntimeEvidenceProvider runtimeEvidenceProvider,
            CognitionSidecarOutcomeRecorder outcomeRecorder,
            @Qualifier("cognitionAsyncExecutor") Executor asyncExecutor) {
        this.sidecarGateway = sidecarGateway;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = new ObjectMapper();
        this.runtimeEvidenceProvider = runtimeEvidenceProvider;
        this.outcomeRecorder = outcomeRecorder;
        this.asyncExecutor = asyncExecutor;
    }

    /** 兼容独立单元测试和非 Spring 宿主；生产由有界 Bean 执行。 */
    public OpsCopilotService(
            CognitionSidecarGateway sidecarGateway,
            JdbcTemplate clickHouseJdbcTemplate,
            OpsRuntimeEvidenceProvider runtimeEvidenceProvider,
            CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this(sidecarGateway, clickHouseJdbcTemplate, runtimeEvidenceProvider, outcomeRecorder, Runnable::run);
    }

    /**
     * 智能故障归因诊断方法
     *
     * @param serviceName 服务名称
     * @param errorMessage 异常错误信息
     * @param stackTrace 详细错误堆栈
     * @return 智能诊断结论与自愈处方
     */
    public DiagnosisResult diagnose(String serviceName, String errorMessage, String stackTrace) {
        log.info("开始执行 Ops 诊断: service={}", serviceName);

        // 收集当前进程可观测的机器与 JVM 指标。
        double cpuUsage = 0.0;
        double physicalMemoryUsage = 0.0;
        double jvmHeapUsage = 0.0;
        try {
            java.lang.management.OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                cpuUsage = sunBean.getCpuLoad() * 100.0;
                long totalPhysicalMemory = sunBean.getTotalMemorySize();
                long freePhysicalMemory = sunBean.getFreeMemorySize();
                if (totalPhysicalMemory > 0) {
                    physicalMemoryUsage = (double) (totalPhysicalMemory - freePhysicalMemory) / totalPhysicalMemory * 100.0;
                }
            }

            long totalHeap = Runtime.getRuntime().totalMemory();
            long freeHeap = Runtime.getRuntime().freeMemory();
            if (totalHeap > 0) {
                jvmHeapUsage = (double) (totalHeap - freeHeap) / totalHeap * 100.0;
            }
        } catch (Throwable t) {
            log.warn("采集 Ops 系统/JVM 指标失败: type={}", t.getClass().getSimpleName());
        }

        // 生产诊断只使用部署与进程身份，不依赖容器内不存在的 Git 工作树。
        OpsRuntimeEvidenceProvider.RuntimeEvidence runtimeEvidence = runtimeEvidenceProvider.snapshot(serviceName);
        String runtimeEvidenceJson = serializeRuntimeEvidence(runtimeEvidence);

        DiagnosisResult result;
        try {
            Map<String, Object> request = Map.of(
                    "serviceName", bounded(serviceName, 120),
                    "errorMessage", bounded(errorMessage, 2000),
                    "stackTrace", bounded(stackTrace, 12000),
                    "cpuUsage", cpuUsage,
                    "physicalMemoryUsage", physicalMemoryUsage,
                    "jvmHeapUsage", jvmHeapUsage,
                    "runtimeEvidence", runtimeEvidence);
            result = sidecarGateway.post(SIDECAR_PATH, request, DiagnosisResult.class);
            if (!isValid(result)) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
                result = deterministicFallback(
                        serviceName, errorMessage, cpuUsage, physicalMemoryUsage, jvmHeapUsage,
                        runtimeEvidenceJson, "invalid_sidecar_response");
            } else if ("DETERMINISTIC_FALLBACK".equals(result.getExecutionPath())) {
                result.setExecutionPath("DETERMINISTIC_FALLBACK");
                if (result.getDegradedReason() == null || result.getDegradedReason().isBlank()) {
                    result.setDegradedReason("sidecar_deterministic_fallback");
                }
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
            } else {
                result.setExecutionPath("SIDECAR");
                result.setDegradedReason(null);
                outcomeRecorder.record(
                        CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                        CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                        CognitionSidecarOutcomeRecorder.Reason.NONE);
            }
        } catch (Exception e) {
            boolean enabled = sidecarGateway.isEnabled();
            recordFallback(enabled
                    ? CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED
                    : CognitionSidecarOutcomeRecorder.Reason.DISABLED);
            log.warn("Python Sidecar Ops 诊断失败，使用确定性规则: type={}",
                    e.getClass().getSimpleName());
            result = deterministicFallback(
                    serviceName, errorMessage, cpuUsage, physicalMemoryUsage, jvmHeapUsage,
                    runtimeEvidenceJson, enabled ? "sidecar_call_failed:" + e.getClass().getSimpleName() : "sidecar_disabled");
        }

        // 诊断记录独立持久化，存储故障不影响当前响应。
        if (clickHouseJdbcTemplate != null) {
            saveDiagnosisRecordAsync(
                    DateTimeUtil.nowUtc(),
                    serviceName,
                    errorMessage,
                    stackTrace,
                    cpuUsage,
                    physicalMemoryUsage,
                    jvmHeapUsage,
                    runtimeEvidenceJson,
                    result
            );
        }

        return result;
    }

    private void recordFallback(CognitionSidecarOutcomeRecorder.Reason reason) {
        outcomeRecorder.record(
                CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                reason);
    }

    private static boolean isValid(DiagnosisResult result) {
        return result != null
                && result.getCause() != null
                && !result.getCause().isBlank()
                && result.getSuggestedAction() != null
                && !result.getSuggestedAction().isBlank()
                && result.getConfidence() >= 0.0f
                && result.getConfidence() <= 1.0f
                && result.getRemediationSteps() != null
                && result.getRemediationSteps().size() <= 12
                && result.getRemediationSteps().stream().allMatch(step -> step != null && !step.isBlank());
    }

    private static DiagnosisResult deterministicFallback(
            String serviceName,
            String errorMessage,
            double cpuUsage,
            double physicalMemoryUsage,
            double jvmHeapUsage,
            String runtimeEvidenceJson,
            String degradedReason) {
        String normalizedError = errorMessage == null ? "" : errorMessage.toLowerCase(java.util.Locale.ROOT);
        if (normalizedError.contains("outofmemory") || jvmHeapUsage >= 90.0d) {
            return DiagnosisResult.builder()
                    .cause("JVM 堆内存压力达到危险区间；当前证据不足以断言具体泄漏点。")
                    .confidence(0.85f)
                    .suggestedAction("CAPTURE_HEAP_DUMP")
                    .remediationSteps(List.of(
                            "先保存堆转储与 GC 日志，再决定是否重启实例。",
                            "核对服务内存上限、堆参数和最近一次稳定构建。"))
                    .executionPath("DETERMINISTIC_FALLBACK")
                    .degradedReason(degradedReason)
                    .build();
        }
        if (normalizedError.contains("timeout") || cpuUsage >= 90.0d) {
            return DiagnosisResult.builder()
                    .cause("运行指标显示依赖超时或 CPU 饱和，需要先确认瓶颈边界。")
                    .confidence(0.75f)
                    .suggestedAction("LIMIT_TRAFFIC_AND_INSPECT")
                    .remediationSteps(List.of(
                            "限制新请求并核对依赖延迟、线程池和 CPU 火焰图。",
                            "确认告警窗口恢复后再解除限流。"))
                    .executionPath("DETERMINISTIC_FALLBACK")
                    .degradedReason(degradedReason)
                    .build();
        }
        if (physicalMemoryUsage >= 90.0d) {
            return DiagnosisResult.builder()
                    .cause("宿主机或容器物理内存压力达到危险区间，需要先保存运行时证据。")
                    .confidence(0.80f)
                    .suggestedAction("CAPTURE_RUNTIME_EVIDENCE")
                    .remediationSteps(List.of(
                            "保存运行时指标和线程/堆证据。",
                            "确认容器内存上限与最近重启记录。"))
                    .executionPath("DETERMINISTIC_FALLBACK")
                    .degradedReason(degradedReason)
                    .build();
        }
        return DiagnosisResult.builder()
                .cause("现有运行证据不足以自动判定根因。")
                .confidence(0.50f)
                .suggestedAction("MANUAL_CHECK")
                .remediationSteps(List.of(
                        "人工核对服务 " + serviceName + " 的受控日志与指标。",
                        "核对部署构建与实例证据：" + bounded(runtimeEvidenceJson, 2000)))
                .executionPath("DETERMINISTIC_FALLBACK")
                .degradedReason(degradedReason)
                .build();
    }

    private static String bounded(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private String serializeRuntimeEvidence(OpsRuntimeEvidenceProvider.RuntimeEvidence runtimeEvidence) {
        try {
            return objectMapper.writeValueAsString(runtimeEvidence);
        } catch (Exception e) {
            log.warn("序列化 Ops 运行证据失败: type={}", e.getClass().getSimpleName());
            return "{\"provenance\":\"RUNTIME_EVIDENCE_UNAVAILABLE\"}";
        }
    }

    /**
     * 异步持久化诊断记录至 ClickHouse
     */
    private void saveDiagnosisRecordAsync(
            LocalDateTime eventTime,
            String serviceName,
            String errorMessage,
            String stackTrace,
            double cpuUsage,
            double memoryUsage,
            double jvmHeapUsage,
            String runtimeEvidence,
            DiagnosisResult result) {
        
        try {
            CompletableFuture.runAsync(() -> {
                String sql = "INSERT INTO cog_ops_diagnosis_records " +
                        "(event_time, service_name, error_message, stack_trace, cpu_usage, memory_usage, jvm_heap_usage, " +
                        "runtime_evidence, cause, confidence, suggested_action, remediation_steps, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
                try {
                    clickHouseJdbcTemplate.update(sql, ps -> {
                        ps.setTimestamp(1, DateTimeUtil.toUtcTimestamp(eventTime));
                        ps.setString(2, serviceName);
                        ps.setString(3, errorMessage);
                        ps.setString(4, stackTrace);
                        ps.setFloat(5, (float) cpuUsage);
                        ps.setFloat(6, (float) memoryUsage);
                        ps.setFloat(7, (float) jvmHeapUsage);
                        ps.setString(8, runtimeEvidence);
                        ps.setString(9, result.getCause());
                        ps.setFloat(10, result.getConfidence());
                        ps.setString(11, result.getSuggestedAction());

                        String[] stepsArray = result.getRemediationSteps() != null
                                ? result.getRemediationSteps().toArray(new String[0]) : new String[0];
                        java.sql.Array sqlArray = ps.getConnection().createArrayOf("String", stepsArray);
                        ps.setArray(12, sqlArray);

                        ps.setTimestamp(13, DateTimeUtil.toUtcTimestamp(DateTimeUtil.nowUtc()));
                    });
                    log.info("Ops 诊断记录已写入 ClickHouse: service={}", serviceName);
                } catch (Exception e) {
                    log.error("写入 Ops 诊断记录失败: service={}, type={}",
                            serviceName, e.getClass().getSimpleName());
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException e) {
            log.warn("Ops 诊断记录队列已满，丢弃本次异步记录: service={}", serviceName);
        }
    }

    /**
     * Ops Copilot 故障诊断结果实体类
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DiagnosisResult {
        /** 根本原因 */
        private String cause;
        /** 置信度 (0.0 - 1.0) */
        private float confidence;
        /** 推荐紧急联动处置动作 */
        private String suggestedAction;
        /** 细化系统稳定性自愈步骤 */
        private List<String> remediationSteps;
        /** 实际执行路径（SIDECAR 或 DETERMINISTIC_FALLBACK） */
        @com.fasterxml.jackson.annotation.JsonProperty("executionPath")
        @com.fasterxml.jackson.annotation.JsonAlias("execution_path")
        private String executionPath;
        /** 确定性降级原因码 */
        @com.fasterxml.jackson.annotation.JsonProperty("degradedReason")
        @com.fasterxml.jackson.annotation.JsonAlias("degraded_reason")
        private String degradedReason;
    }
}
