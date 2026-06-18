package com.crypto.cognition.report;

import com.crypto.cognition.config.CognitionProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 用户月度认知诊断复盘服务。
 * <p>
 * 标准化 Java + Python 混合双引擎认知计算架构的组成部分。
 * Java 侧充当事务、控制和数据整合层，负责从 MySQL {@code decision_journals} 检索用户当月的决策快照历史，
 * 从 ClickHouse {@code cog_feedback_log} 统计全局/用户决策胜率；
 * 随后向无状态的 Python FastAPI 微服务发起智能认知诊断请求；
 * 最终将产出的 Markdown 报告解析、评分（基于胜率和指标）并持久化至 ClickHouse {@code crypto_data.user_monthly_reports} 中。
 * 具备双轨降级自愈机制，即使 Python 端或大模型超时宕机，Java 亦能自动产出合规的本地模板报告。
 * </p>
 *
 * @author Antigravity
 * @since 1.0.0
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class MonthlyReviewService {

    private final JdbcTemplate mysqlJdbcTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final CognitionProperties cognitionProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    @Deprecated(since = "3.0.0")
    public MonthlyReviewService(
            JdbcTemplate mysqlJdbcTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            CognitionProperties cognitionProperties,
            ObjectMapper objectMapper) {
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.cognitionProperties = cognitionProperties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 生成月度个人认知诊断与复盘报告，并落库 ClickHouse。
     *
     * @param userId 用户 ID
     * @param year   年份
     * @param month  月份
     * @return 生成的报告 Markdown 内容
     */
    @Deprecated(since = "3.0.0")
    public String generateMonthlyReport(Long userId, int year, int month) {
        log.info("开始为用户 {} 生成月度认知报告, 周期: {}-{}", userId, year, month);
        
        String yearMonth = String.format("%04d-%02d", year, month);

        // 1. 计算 ClickHouse 中的决策胜率 (verdict_accuracy)
        float winRate = calculateVerdictAccuracy(year, month);
        log.info("用户 {} 周期 {} 的决策胜率: {}", userId, yearMonth, winRate);

        // 2. 从 MySQL 拉取用户该月份的全部决策行为快照历史
        String decisionHistoryJson = fetchDecisionHistoryJson(userId, yearMonth);

        // 3. 代理请求 Python FastAPI 引擎获取 AI 月度诊断报告
        String reportMarkdown = callPythonReviewEngine(userId, year, month, winRate, decisionHistoryJson);

        // 4. 根据胜率，在 Java 侧精密计算用户综合认知得分 (cognitive_score)
        // 评分公式: 60 分基础分 + 胜率 * 40，保证及格线 60 分
        float cognitiveScore = 60.0f + winRate * 40.0f;
        if (cognitiveScore > 100.0f) {
            cognitiveScore = 100.0f;
        }

        // 5. 生成报告 ID，并将报告归档写入 ClickHouse 表 crypto_data.user_monthly_reports
        String reportId = UUID.randomUUID().toString().replace("-", "");
        saveReportToClickHouse(reportId, userId, yearMonth, reportMarkdown, cognitiveScore, winRate);

        return reportMarkdown;
    }

    /**
     * 从 ClickHouse 统计当月决策准确率/胜率。
     */
    private float calculateVerdictAccuracy(int year, int month) {
        try {
            int yyyymm = year * 100 + month;
            String sql = "SELECT count() as total, countIf(decision_action = 'ACCEPT') as accepts " +
                         "FROM cog_feedback_log WHERE toYYYYMM(alert_time) = ?";
            
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    long total = rs.getLong("total");
                    long accepts = rs.getLong("accepts");
                    if (total > 0) {
                        return (float) accepts / total;
                    }
                }
                return 0.75f; // 若无反馈样本，提供 75% 默认基准胜率
            }, yyyymm);
        } catch (Exception e) {
            log.warn("从 ClickHouse 统计当月决策胜率失败，将使用默认基准值 75%. 异常: {}", e.getMessage());
            return 0.75f;
        }
    }

    /**
     * 从 MySQL 中检索当月该用户的所有决策轨迹。
     */
    private String fetchDecisionHistoryJson(Long userId, String yearMonth) {
        try {
            String sql = "SELECT action_type, action_detail, feature_snapshot, created_at " +
                         "FROM decision_journals " +
                         "WHERE user_id = ? AND DATE_FORMAT(created_at, '%Y-%m') = ? " +
                         "ORDER BY created_at ASC";
            
            List<Map<String, Object>> history = mysqlJdbcTemplate.query(sql, (rs, rowNum) -> {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("actionType", rs.getString("action_type"));
                map.put("actionDetail", rs.getString("action_detail"));
                map.put("featureSnapshot", rs.getString("feature_snapshot"));
                map.put("createdAt", rs.getTimestamp("created_at").toString());
                return map;
            }, userId, yearMonth);
            
            return objectMapper.writeValueAsString(history);
        } catch (Exception e) {
            log.error("从 MySQL 查询用户当月决策记录失败: {}", e.getMessage());
            return "[]";
        }
    }

    /**
     * 代理调用 Python FastAPI 执行大模型月度因果诊断复盘。
     */
    private String callPythonReviewEngine(Long userId, int year, int month, float winRate, String historyJson) {
        if (!cognitionProperties.isEnabled()) {
            log.info("认知模块关闭，自动降级为本地生成");
            return generateLocalFallbackReport(userId, year, month, winRate);
        }

        try {
            String targetUrl = cognitionProperties.getPythonEngineUrl() + "/api/cognition/review/monthly";
            log.info("向 Python 认知引擎发起月度认知复盘请求: {}", targetUrl);

            MonthlyReviewRequestDto requestDto = MonthlyReviewRequestDto.builder()
                    .userId(userId)
                    .year(year)
                    .month(month)
                    .verdictWinRate(winRate)
                    .decisionHistoryJson(historyJson)
                    .build();

            String jsonPayload = objectMapper.writeValueAsString(requestDto);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                MonthlyReviewResponseDto responseDto = objectMapper.readValue(response.body(), MonthlyReviewResponseDto.class);
                log.info("Python FastAPI 月度认知复盘报告生成成功");
                return responseDto.getReportMarkdown();
            } else {
                log.warn("Python 认知引擎返回异常状态码: {}, 触发本地报告自愈降级", response.statusCode());
            }
        } catch (Exception e) {
            log.error("请求 Python FastAPI 生成月度诊断报告失败: {}, 自动触发本地降级自愈", e.getMessage());
        }

        return generateLocalFallbackReport(userId, year, month, winRate);
    }

    /**
     * 本地防线自愈机制：大模型微服务不可用时，以固定精美 Markdown 模板返回降级报告。
     */
    private String generateLocalFallbackReport(Long userId, int year, int month, float winRate) {
        float cognitiveScore = 60.0f + winRate * 40.0f;
        if (cognitiveScore > 100.0f) {
            cognitiveScore = 100.0f;
        }

        return String.format(
                "# ⚠️ 月度认知复盘与诊断报告 (生成降级)\n\n" +
                "由于大模型复盘诊断服务繁忙，本月（%d年%02d月）报告进行策略性本地降级处理。\n\n" +
                "### 📊 核心指标总结\n" +
                "- **用户 ID**: `%d`\n" +
                "- **当月胜率**: `%.2f%%`\n" +
                "- **认知得分**: `%.2f`\n\n" +
                "**认知修正建议**：当月决策记录已全量归档。建议用户根据 `%.2f%%` 胜率表现，" +
                "回顾高回撤决策节点，手动检查是否存在止损不坚决或盲目追高的倾向。",
                year, month, userId, winRate * 100.0f, cognitiveScore, winRate * 100.0f
        );
    }

    /**
     * 将生成好的报告落库 ClickHouse。
     */
    private void saveReportToClickHouse(String reportId, Long userId, String yearMonth, String content, float score, float winRate) {
        String sql = "INSERT INTO crypto_data.user_monthly_reports (report_id, user_id, year_month, content, cognitive_score, verdict_accuracy) " +
                     "VALUES (?, ?, ?, ?, ?, ?)";
        try {
            clickHouseJdbcTemplate.update(sql, reportId, userId, yearMonth, content, score, winRate);
            log.info("月度报告成功持久化至 ClickHouse: reportId={}, yearMonth={}", reportId, yearMonth);
        } catch (Exception e) {
            log.error("月度报告持久化至 ClickHouse 失败: {}", e.getMessage(), e);
            throw new RuntimeException("ClickHouse 写入失败: " + e.getMessage(), e);
        }
    }

    // ══════════════════════════════════════════════════════════
    // 请求与响应数据传输 DTO
    // ══════════════════════════════════════════════════════════

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class MonthlyReviewRequestDto {
        @JsonProperty("userId")
        private Long userId;

        @JsonProperty("year")
        private int year;

        @JsonProperty("month")
        private int month;

        @JsonProperty("verdictWinRate")
        private float verdictWinRate;

        @JsonProperty("decisionHistoryJson")
        private String decisionHistoryJson;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class MonthlyReviewResponseDto {
        @JsonProperty("reportMarkdown")
        private String reportMarkdown;
    }
}
