package com.crypto.cognition.report;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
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
import com.crypto.common.utils.DateTimeUtil;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 用户月度认知诊断复盘服务。
 * <p>
 * Java 负责事务、控制和数据整合，从 MySQL {@code decision_journals} 检索用户当月的决策快照历史，
 * 从 ClickHouse {@code cog_feedback_log} 统计全局建议接受率（该表不含 user_id，不能冒充个人胜率）；
 * 随后向无状态的 Python Sidecar 发起认知诊断请求；
 * 最终将产出的 Markdown 报告及其指标可用性持久化至 ClickHouse {@code crypto_data.user_monthly_reports} 中。
 * Python 或模型不可用时，Java 生成字段兼容且不调用模型的本地模板报告。
 * </p>
 *
 */
@Slf4j
@Service
public class MonthlyReviewService {

    private final JdbcTemplate mysqlJdbcTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final CognitionSidecarGateway sidecarGateway;
    private final CognitionSidecarOutcomeRecorder outcomeRecorder;
    private final ObjectMapper objectMapper;

    @Autowired
    public MonthlyReviewService(
            JdbcTemplate mysqlJdbcTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            CognitionSidecarGateway sidecarGateway,
            ObjectMapper objectMapper,
            CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.sidecarGateway = sidecarGateway;
        this.objectMapper = objectMapper;
        this.outcomeRecorder = outcomeRecorder;
    }

    /**
     * 生成月度个人认知诊断与复盘报告，并落库 ClickHouse。
     *
     * @param userId 用户 ID
     * @param year   年份
     * @param month  月份
     * @return 生成的报告 Markdown 内容
     */
    public String generateMonthlyReport(Long userId, int year, int month) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId must be positive");
        }
        if (year < 2000 || year > 2200 || month < 1 || month > 12) {
            throw new IllegalArgumentException("year/month is out of range");
        }
        log.info("开始为用户 {} 生成月度认知报告, 周期: {}-{}", userId, year, month);
        
        String yearMonth = String.format("%04d-%02d", year, month);

        // cog_feedback_log 没有 user_id，这里只能提供全局建议接受率作为背景，不是个人胜率或收益。
        FeedbackMetric feedbackMetric = calculateFeedbackMetric(year, month);
        log.info("周期 {} 的全局建议接受率状态: status={}, samples={}",
                yearMonth, feedbackMetric.status(), feedbackMetric.sampleCount());

        // 第二步：从 MySQL 拉取用户当月的决策行为快照。
        String decisionHistoryJson = fetchDecisionHistoryJson(userId, yearMonth);

        // 第三步：请求 Python Sidecar 生成月度诊断报告。
        String reportMarkdown = callPythonReviewEngine(
                userId, year, month, feedbackMetric, decisionHistoryJson);

        // 第四步：生成报告 ID，并归档到 ClickHouse 月报表。
        String reportId = UUID.randomUUID().toString().replace("-", "");
        saveReportToClickHouse(reportId, userId, yearMonth, reportMarkdown, feedbackMetric);

        return reportMarkdown;
    }

    /**
     * 从 ClickHouse 统计当月决策准确率/胜率。
     */
    private FeedbackMetric calculateFeedbackMetric(int year, int month) {
        try {
            int yyyymm = year * 100 + month;
            String sql = "SELECT count() as total, countIf(decision_action = 'ACCEPT') as accepts " +
                         "FROM cog_feedback_log WHERE toYYYYMM(alert_time) = ?";
            
            FeedbackMetric metric = clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    long total = rs.getLong("total");
                    long accepts = rs.getLong("accepts");
                    if (total > 0) {
                        return new FeedbackMetric("AVAILABLE", total, (float) accepts / total);
                    }
                }
                return FeedbackMetric.noSample();
            }, yyyymm);
            return metric == null ? FeedbackMetric.unavailable() : metric;
        } catch (Exception e) {
            log.warn("从 ClickHouse 统计当月建议接受率失败，指标标记为 UNAVAILABLE: reason={}",
                    e.getClass().getSimpleName());
            return FeedbackMetric.unavailable();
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
                map.put("createdAt", DateTimeUtil.formatUtcInstant(
                        DateTimeUtil.dateToUtcDateTime(rs.getTimestamp("created_at"))));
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
    private String callPythonReviewEngine(
            Long userId,
            int year,
            int month,
            FeedbackMetric feedbackMetric,
            String historyJson) {
        if (!sidecarGateway.isEnabled()) {
            recordFallback(CognitionSidecarOutcomeRecorder.Reason.DISABLED);
            log.info("认知模块关闭，自动降级为本地生成");
            return generateLocalFallbackReport(userId, year, month, feedbackMetric);
        }

        try {
            MonthlyReviewRequestDto requestDto = MonthlyReviewRequestDto.builder()
                    .userId(userId)
                    .year(year)
                    .month(month)
                    .feedbackMetricStatus(feedbackMetric.status())
                    .feedbackSampleCount(feedbackMetric.sampleCount())
                    .recommendationAcceptanceRate(feedbackMetric.acceptanceRate())
                    .decisionHistoryJson(historyJson)
                    .build();

            MonthlyReviewResponseDto responseDto = sidecarGateway.post(
                    "/api/cognition/review/monthly",
                    requestDto,
                    MonthlyReviewResponseDto.class);
            if (responseDto == null
                    || responseDto.getReportMarkdown() == null
                    || responseDto.getReportMarkdown().isBlank()) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
                return generateLocalFallbackReport(userId, year, month, feedbackMetric);
            }
            outcomeRecorder.record(
                    CognitionSidecarOutcomeRecorder.Capability.MONTHLY_REVIEW,
                    CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                    CognitionSidecarOutcomeRecorder.Reason.NONE);
            log.info("Python Sidecar 月度认知复盘报告生成成功");
            return responseDto.getReportMarkdown();
        } catch (Exception e) {
            recordFallback(CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
            log.warn("Python Sidecar 月度复盘失败，自动触发本地降级: type={}",
                    e.getClass().getSimpleName());
        }

        return generateLocalFallbackReport(userId, year, month, feedbackMetric);
    }

    private void recordFallback(CognitionSidecarOutcomeRecorder.Reason reason) {
        outcomeRecorder.record(
                CognitionSidecarOutcomeRecorder.Capability.MONTHLY_REVIEW,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                reason);
    }

    /**
     * 本地防线自愈机制：大模型微服务不可用时，以固定精美 Markdown 模板返回降级报告。
     */
    private String generateLocalFallbackReport(
            Long userId,
            int year,
            int month,
            FeedbackMetric feedbackMetric) {
        String metricValue = feedbackMetric.isAvailable()
                ? String.format("%.2f%%（全局，样本 %d）",
                        feedbackMetric.acceptanceRate() * 100.0f, feedbackMetric.sampleCount())
                : "不可用（" + feedbackMetric.status() + "）";
        return String.format(
                "# ⚠️ 月度认知复盘与诊断报告 (生成降级)\n\n" +
                "由于大模型复盘诊断服务繁忙，本月（%d年%02d月）报告进行策略性本地降级处理。\n\n" +
                "### 📊 核心指标总结\n" +
                "- **用户 ID**: `%d`\n" +
                "- **全局建议接受率**: `%s`\n\n" +
                "该指标只表示反馈日志中的 ACCEPT 占比，不是个人胜率、收益率或认知评分。" +
                "请结合下方原始决策历史逐条复盘，样本或 outcome 不足时不发布质量结论。",
                year, month, userId, metricValue
        );
    }

    /**
     * 将生成好的报告落库 ClickHouse。
     */
    private void saveReportToClickHouse(
            String reportId,
            Long userId,
            String yearMonth,
            String content,
            FeedbackMetric feedbackMetric) {
        String sql = "INSERT INTO crypto_data.user_monthly_reports "
                + "(report_id, user_id, year_month, content, feedback_metric_status, "
                + "feedback_sample_count, recommendation_acceptance_rate) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try {
            clickHouseJdbcTemplate.update(
                    sql,
                    reportId,
                    userId,
                    yearMonth,
                    content,
                    feedbackMetric.status(),
                    feedbackMetric.sampleCount(),
                    feedbackMetric.acceptanceRate());
            log.info("月度报告成功持久化至 ClickHouse: reportId={}, yearMonth={}", reportId, yearMonth);
        } catch (Exception e) {
            log.error("月度报告持久化至 ClickHouse 失败: {}", e.getMessage(), e);
            throw new RuntimeException("ClickHouse 写入失败: " + e.getMessage(), e);
        }
    }

    // Java 与 Python 之间的月报请求和响应契约。

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MonthlyReviewRequestDto {
        @JsonProperty("userId")
        private Long userId;

        @JsonProperty("year")
        private int year;

        @JsonProperty("month")
        private int month;

        @JsonProperty("feedbackMetricStatus")
        private String feedbackMetricStatus;

        @JsonProperty("feedbackSampleCount")
        private long feedbackSampleCount;

        @JsonProperty("recommendationAcceptanceRate")
        private float recommendationAcceptanceRate;

        @JsonProperty("decisionHistoryJson")
        private String decisionHistoryJson;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MonthlyReviewResponseDto {
        @JsonProperty("reportMarkdown")
        private String reportMarkdown;
    }

    static record FeedbackMetric(String status, long sampleCount, float acceptanceRate) {
        static FeedbackMetric noSample() {
            return new FeedbackMetric("NO_SAMPLE", 0L, 0.0f);
        }

        static FeedbackMetric unavailable() {
            return new FeedbackMetric("UNAVAILABLE", 0L, 0.0f);
        }

        boolean isAvailable() {
            return "AVAILABLE".equals(status) && sampleCount > 0L;
        }
    }
}
