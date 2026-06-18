package com.crypto.cognition.ops;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmPurpose;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Ops Copilot 故障归因智能体服务
 *
 * <p>提供全自动的系统级故障诊断与修复建议生成：
 * 1. 采集当前主机的 JVM 内存占用、堆占比及系统物理内存与 CPU 负载；
 * 2. 抓取工作区最近 24 小时的 Git 代码变更差异 (Git Diff)；
 * 3. 联合收集到的异常堆栈上下文，调用 LLM 进行全自动的因果归因与处方生成；
 * 4. 异步持久化诊断结果至 ClickHouse (ReplacingMergeTree)。</p>
 *
 * @author Qingyang Han
 * @since 3.4.0
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class OpsCopilotService {

    private final LlmGateway llmGateway;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    @Deprecated(since = "3.0.0")
    public OpsCopilotService(
            LlmGateway llmGateway,
            @Autowired(required = false) @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.llmGateway = llmGateway;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = new ObjectMapper();
    }

    /**
     * 智能故障归因诊断方法
     *
     * @param serviceName 服务名称
     * @param errorMessage 异常错误信息
     * @param stackTrace 详细错误堆栈
     * @return 智能诊断结论与自愈处方
     */
    @Deprecated(since = "3.0.0")
    public DiagnosisResult diagnose(String serviceName, String errorMessage, String stackTrace) {
        log.info("Ops Copilot starting diagnosis for service: {}, error: {}", serviceName, errorMessage);

        // 1. 收集机器/JVM指标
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
            log.warn("Failed to gather system/JVM metrics for Ops Copilot: {}", t.getMessage());
        }

        // 2. 收集 Git 代码差异
        String gitDiff = gatherGitDiffSummary();

        // 3. 构建大模型诊断提示词
        String systemPrompt = "你是一个顶尖的系统稳定性专家与故障运维分析智能体。你将分析系统异常、JVM性能指标和最近的代码变更(Git Diff)，诊断根本原因，给出置信度，以及具体、可操作的修复建议。";
        String userMessage = String.format(
                "【服务名称】: %s\n" +
                "【错误消息】: %s\n" +
                "【堆栈信息】:\n%s\n\n" +
                "【CPU使用率】: %.2f%%\n" +
                "【物理内存使用率】: %.2f%%\n" +
                "【JVM堆内存使用率】: %.2f%%\n" +
                "【近期代码提交日志】:\n%s\n\n" +
                "请按照以下 JSON 格式响应，不要包含任何额外的Markdown包裹（如```json），确保可以直接被解析:\n" +
                "{\n" +
                "  \"cause\": \"故障原因分析\",\n" +
                "  \"confidence\": 0.95,\n" +
                "  \"suggestedAction\": \"建议紧急动作\",\n" +
                "  \"remediationSteps\": [\n" +
                "    \"步骤一...\",\n" +
                "    \"步骤二...\"\n" +
                "  ]\n" +
                "}",
                serviceName, errorMessage, stackTrace, cpuUsage, physicalMemoryUsage, jvmHeapUsage, gitDiff
        );

        LlmRequest request = LlmRequest.builder()
                .purpose(LlmPurpose.OPS_DIAGNOSTIC)
                .systemPrompt(systemPrompt)
                .userMessage(userMessage)
                .budgetTokens(4000)
                .temperature(0.3)
                .build();

        DiagnosisResult result;
        try {
            LlmResponse response = llmGateway.complete(request);
            String json = cleanJsonResponse(response.getContent());
            result = objectMapper.readValue(json, DiagnosisResult.class);
        } catch (Exception e) {
            log.error("LLM diagnosis completion or parsing failed: {}", e.getMessage(), e);
            result = DiagnosisResult.builder()
                    .cause("大模型分析失败，降级为常规诊断。异常原因可能由于以下原因引发：" + errorMessage)
                    .confidence(0.5f)
                    .suggestedAction("MANUAL_CHECK")
                    .remediationSteps(List.of(
                            "请人工排查服务 " + serviceName + " 的异常日志。",
                            "检查近期系统指标：CPU " + String.format("%.2f%%", cpuUsage) + " / JVM堆内存 " + String.format("%.2f%%", jvmHeapUsage),
                            "排查本地代码变更：" + (gitDiff.length() > 200 ? gitDiff.substring(0, 200) + "..." : gitDiff)
                    ))
                    .build();
        }

        // 4. 异步将结果持久化至 ClickHouse
        if (clickHouseJdbcTemplate != null) {
            saveDiagnosisRecordAsync(
                    LocalDateTime.now(),
                    serviceName,
                    errorMessage,
                    stackTrace,
                    cpuUsage,
                    physicalMemoryUsage,
                    jvmHeapUsage,
                    gitDiff,
                    result
            );
        }

        return result;
    }

    /**
     * 清理 LLM 回应中的 JSON 格式（如包裹在 Markdown 代码块中的情况）
     */
    private String cleanJsonResponse(String content) {
        if (content == null) return "{}";
        String clean = content.trim();
        if (clean.startsWith("```json")) {
            clean = clean.substring("```json".length());
        } else if (clean.startsWith("```")) {
            clean = clean.substring("```".length());
        }
        if (clean.endsWith("```")) {
            clean = clean.substring(0, clean.length() - "```".length());
        }
        return clean.trim();
    }

    /**
     * 收集本地最近提交的 Git 信息与 Diff
     */
    private String gatherGitDiffSummary() {
        try {
            File workspaceDir = new File("/Users/hanqingyang.3/Desktop/project/crypto");
            if (!workspaceDir.exists() || !workspaceDir.isDirectory()) {
                return "Workspace directory does not exist";
            }

            ProcessBuilder pb = new ProcessBuilder("git", "log", "-n", "3", "--oneline");
            pb.directory(workspaceDir);
            Process process = pb.start();
            boolean finished = process.waitFor(5, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "Git command timed out (5s)";
            }
            if (process.exitValue() != 0) {
                return "Git command failed with exit code: " + process.exitValue();
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                StringBuilder sb = new StringBuilder();
                sb.append("Recent Commits:\n");
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                }
                return sb.toString();
            }
        } catch (Exception e) {
            log.warn("Failed to gather git diff summary for Ops Copilot: {}", e.getMessage());
            return "No code changes detected or Git is unavailable: " + e.getMessage();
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
            String gitDiffSummary,
            DiagnosisResult result) {
        
        CompletableFuture.runAsync(() -> {
            String sql = "INSERT INTO cog_ops_diagnosis_records " +
                    "(event_time, service_name, error_message, stack_trace, cpu_usage, memory_usage, jvm_heap_usage, " +
                    "git_diff_summary, cause, confidence, suggested_action, remediation_steps, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            
            try {
                clickHouseJdbcTemplate.update(sql, ps -> {
                    ps.setTimestamp(1, java.sql.Timestamp.valueOf(eventTime));
                    ps.setString(2, serviceName);
                    ps.setString(3, errorMessage);
                    ps.setString(4, stackTrace);
                    ps.setFloat(5, (float) cpuUsage);
                    ps.setFloat(6, (float) memoryUsage);
                    ps.setFloat(7, (float) jvmHeapUsage);
                    ps.setString(8, gitDiffSummary);
                    ps.setString(9, result.getCause());
                    ps.setFloat(10, result.getConfidence());
                    ps.setString(11, result.getSuggestedAction());
                    
                    String[] stepsArray = result.getRemediationSteps() != null ? 
                            result.getRemediationSteps().toArray(new String[0]) : new String[0];
                    java.sql.Array sqlArray = ps.getConnection().createArrayOf("String", stepsArray);
                    ps.setArray(12, sqlArray);
                    
                    ps.setTimestamp(13, java.sql.Timestamp.valueOf(LocalDateTime.now()));
                });
                log.info("Successfully persisted ops diagnosis record in ClickHouse for service {}", serviceName);
            } catch (Exception e) {
                log.error("Failed to persist ops diagnosis record in ClickHouse for service {}: {}", serviceName, e.getMessage(), e);
            }
        });
    }

    /**
     * Ops Copilot 故障诊断结果实体类
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class DiagnosisResult {
        /** 根本原因 */
        private String cause;
        /** 置信度 (0.0 - 1.0) */
        private float confidence;
        /** 推荐紧急联动处置动作 */
        private String suggestedAction;
        /** 细化系统稳定性自愈步骤 */
        private List<String> remediationSteps;
    }
}
