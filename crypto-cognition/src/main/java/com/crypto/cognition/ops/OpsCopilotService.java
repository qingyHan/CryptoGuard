package com.crypto.cognition.ops;

import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.port.outbound.OpsRuntimeEvidenceProvider;
import com.crypto.common.utils.DateTimeUtil;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Java 采集已观测的事实并记录结果；Python 独占 Ops 诊断和确定性降级规则。 */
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
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
            justification = "侧车端口和 JdbcTemplate 是容器管理的共享依赖，不是调用方传入的领域状态")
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

    public DiagnosisResult diagnose(String serviceName, String errorMessage, String stackTrace) {
        if (serviceName == null || serviceName.isBlank() || serviceName.length() > 120) {
            outcomeRecorder.record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                    CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                    CognitionSidecarOutcomeRecorder.Reason.PRECONDITION_FAILED);
            throw new CognitionDiagnosisException(CognitionDiagnosisException.Failure.INPUT_REJECTED);
        }
        OpsRuntimeEvidenceProvider.RuntimeEvidence observed = runtimeEvidenceProvider.snapshot();
        boolean targetObserved = observed != null && serviceName.equals(observed.serviceName());
        Double cpu = targetObserved ? observed.cpuUsage() : null;
        Double physicalMemory = targetObserved ? observed.physicalMemoryUsage() : null;
        Double heap = targetObserved ? observed.jvmHeapUsage() : null;
        Object evidence = targetObserved ? observed : Map.of(
                "provenance", "UNAVAILABLE", "serviceName", serviceName,
                "observerServiceName", observed == null ? "" : observed.serviceName());
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("serviceName", serviceName);
        request.put("errorMessage", bounded(errorMessage, 2000));
        request.put("stackTrace", bounded(stackTrace, 12000));
        request.put("cpuUsage", cpu);
        request.put("physicalMemoryUsage", physicalMemory);
        request.put("jvmHeapUsage", heap);
        request.put("runtimeEvidence", evidence);

        DiagnosisResult result;
        try {
            result = sidecarGateway.post(SIDECAR_PATH, request, DiagnosisResult.class);
        } catch (RuntimeException failure) {
            CognitionDiagnosisException rejected = CognitionDiagnosisException.fromSidecarFailure(failure);
            outcomeRecorder.record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                    CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                    !sidecarGateway.isEnabled() ? CognitionSidecarOutcomeRecorder.Reason.DISABLED
                            : rejected.failure() == CognitionDiagnosisException.Failure.INPUT_REJECTED
                                    ? CognitionSidecarOutcomeRecorder.Reason.PRECONDITION_FAILED
                                    : CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
            log.warn("Python Ops 诊断调用失败: failureType={}", failure.getClass().getSimpleName());
            throw rejected;
        }
        if (!isValid(result)) {
            outcomeRecorder.record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                    CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                    CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
            throw new CognitionDiagnosisException(CognitionDiagnosisException.Failure.INVALID_RESPONSE);
        }
        var path = CognitionSidecarOutcomeRecorder.ExecutionPath.valueOf(result.executionPath());
        outcomeRecorder.record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE, path,
                path == CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR
                        ? CognitionSidecarOutcomeRecorder.Reason.NONE : CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
        if (clickHouseJdbcTemplate != null) {
            saveDiagnosisRecordAsync(DateTimeUtil.nowUtc(), serviceName, errorMessage, stackTrace,
                    cpu, physicalMemory, heap, serializeRuntimeEvidence(evidence), result);
        } else {
            outcomeRecorder.recordOpsArchiveDegraded(
                    CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.STORAGE_UNAVAILABLE);
            log.warn("Ops 诊断归档存储未装配，本次记录未写入");
        }
        return result;
    }

    private static boolean isValid(DiagnosisResult result) {
        return result != null
                && result.cause() != null && !result.cause().isBlank() && result.cause().length() <= 2000
                && result.suggestedAction() != null && !result.suggestedAction().isBlank()
                && result.suggestedAction().length() <= 120
                && result.confidence() != null && result.confidence() >= 0.0f && result.confidence() <= 1.0f
                && result.remediationSteps() != null && result.remediationSteps().size() <= 12
                && result.remediationSteps().stream().allMatch(step -> step != null && !step.isBlank())
                && (CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR.name().equals(result.executionPath())
                        || (CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK.name().equals(result.executionPath())
                                && result.degradedReason() != null && !result.degradedReason().isBlank()
                                && result.degradedReason().length() <= 256));
    }

    private static String bounded(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private String serializeRuntimeEvidence(Object runtimeEvidence) {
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
            Double cpuUsage,
            Double memoryUsage,
            Double jvmHeapUsage,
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
                        setOptionalMetric(ps, 5, cpuUsage);
                        setOptionalMetric(ps, 6, memoryUsage);
                        setOptionalMetric(ps, 7, jvmHeapUsage);
                        ps.setString(8, runtimeEvidence);
                        ps.setString(9, result.cause());
                        ps.setFloat(10, result.confidence());
                        ps.setString(11, result.suggestedAction());

                        String[] stepsArray = result.remediationSteps() != null
                                ? result.remediationSteps().toArray(new String[0]) : new String[0];
                        java.sql.Array sqlArray = ps.getConnection().createArrayOf("String", stepsArray);
                        ps.setArray(12, sqlArray);

                        ps.setTimestamp(13, DateTimeUtil.toUtcTimestamp(DateTimeUtil.nowUtc()));
                    });
                    log.info("Ops 诊断记录已写入 ClickHouse: service={}", serviceName);
                } catch (Exception e) {
                    outcomeRecorder.recordOpsArchiveDegraded(
                            CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.WRITE_FAILED);
                    log.error("写入 Ops 诊断记录失败: type={}", e.getClass().getSimpleName());
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException e) {
            outcomeRecorder.recordOpsArchiveDegraded(
                    CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.EXECUTOR_REJECTED);
            log.warn("Ops 诊断归档执行器拒绝任务，本次记录未写入");
        }
    }

    private static void setOptionalMetric(PreparedStatement statement, int index, Double value) throws SQLException {
        if (value == null) statement.setNull(index, Types.FLOAT);
        else statement.setFloat(index, value.floatValue());
    }

    /**
     * Ops Copilot 故障诊断结果实体类
     */
    @Builder(toBuilder = true)
    public record DiagnosisResult(
            String cause,
            Float confidence,
            String suggestedAction,
            List<String> remediationSteps,
            @JsonProperty("executionPath") @JsonAlias("execution_path") String executionPath,
            @JsonProperty("degradedReason") @JsonAlias("degraded_reason") String degradedReason) {
        public DiagnosisResult {
            remediationSteps = remediationSteps == null ? null : List.copyOf(remediationSteps);
        }

        public List<String> remediationSteps() {
            return remediationSteps == null ? null : List.copyOf(remediationSteps);
        }
    }
}
