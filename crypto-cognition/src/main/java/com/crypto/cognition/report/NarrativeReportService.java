package com.crypto.cognition.report;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 叙事性日报与周报生成服务。
 * <p>
 * 并发拉取过去 24 小时或 7 天的高危告警事件，利用 Why-Engine 并行分析根因，
 * 并代理请求 Python FastAPI AI 微服务进行全局叙事聚合与降噪，最终产出结构化 Markdown 报告并落库 ClickHouse。
 * 若 Python 端离线或未启用，则完美触发 100% 确定性的本地模板优雅降级。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class NarrativeReportService {

    private final WhyEngineService whyEngineService;
    private final JdbcTemplate mysqlJdbcTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ObjectMapper objectMapper;
    private final CognitionProperties cognitionProperties;
    private final HttpClient httpClient;

    @Autowired
    @Deprecated(since = "3.0.0")
    public NarrativeReportService(
            WhyEngineService whyEngineService,
            JdbcTemplate mysqlJdbcTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            ObjectMapper objectMapper,
            CognitionProperties cognitionProperties) {
        this.whyEngineService = whyEngineService;
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = objectMapper;
        this.cognitionProperties = cognitionProperties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 专门用于单元测试的包私有构造函数，支持注入 Mock 好的 HttpClient。
     */
    @Deprecated(since = "3.0.0")
    NarrativeReportService(
            WhyEngineService whyEngineService,
            JdbcTemplate mysqlJdbcTemplate,
            JdbcTemplate clickHouseJdbcTemplate,
            ObjectMapper objectMapper,
            CognitionProperties cognitionProperties,
            HttpClient httpClient) {
        this.whyEngineService = whyEngineService;
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = objectMapper;
        this.cognitionProperties = cognitionProperties;
        this.httpClient = httpClient;
    }


    /**
     * 生成叙事报告（DAILY 或 WEEKLY）。
     *
     * @param type 报告类型，"DAILY" 或 "WEEKLY"
     * @return 报告生成结果
     */
    @Deprecated(since = "3.0.0")
    public NarrativeReportResult generateReport(String type) {
        log.info("开始生成叙事报告: 类型={}", type);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime startTime = "DAILY".equalsIgnoreCase(type) ? now.minusDays(1) : now.minusDays(7);

        // 1. 从 MySQL 中拉取高危告警记录
        List<MarketEvent> events = fetchHighSeverityAlerts(startTime);
        log.info("拉取到高危告警数: {}, 开始时间={}", events.size(), startTime);

        if (events.isEmpty()) {
            log.info("该时间段内无高危告警，生成空报告降级");
            return saveEmptyReport(type);
        }

        // 2. 利用虚拟线程池并发为每个告警构建 Evidence Graph 并通过 WhyEngine 进行因果追因
        List<WhyResponse> analysisList = runConcurrentAnalysis(events);
        log.info("并发追因分析完成，成功收集到 {} 条有效因果分析结果", analysisList.size());

        // 3. 统计严重程度分布并构建 JSON 载荷
        String severityDistributionJson = computeSeverityDistribution(events);

        // 4. 调用大模型网关将局部论断聚合为 Markdown 整合报告
        NarrativeReportResult result = aggregateAndGenerateMarkdown(type, analysisList, severityDistributionJson);

        // 5. 将报告持久化写入 ClickHouse 叙事报告宽表
        saveReportToClickHouse(result);

        return result;
    }

    private List<MarketEvent> fetchHighSeverityAlerts(LocalDateTime startTime) {
        String sql = "SELECT alert_id, alert_type, symbol, trigger_time, message, metadata " +
                 "FROM alert_records " +
                 "WHERE severity IN ('HIGH', 'CRITICAL') AND trigger_time >= ? " +
                 "ORDER BY trigger_time DESC";

        try {
            return mysqlJdbcTemplate.query(sql, (rs, rowNum) -> {
                String metadataStr = rs.getString("metadata");
                return MarketEvent.builder()
                        .eventId(rs.getString("alert_id"))
                        .eventType(rs.getString("alert_type"))
                        .symbol(rs.getString("symbol"))
                        .triggerTime(rs.getTimestamp("trigger_time").toLocalDateTime())
                        .message(rs.getString("message"))
                        .payloadJson(metadataStr != null ? metadataStr : "{}")
                        .build();
            }, java.sql.Timestamp.valueOf(startTime));
        } catch (Exception e) {
            log.error("从 MySQL 查询告警记录失败: {}", e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    private List<WhyResponse> runConcurrentAnalysis(List<MarketEvent> events) {
        // 使用 Java 21 虚拟线程池
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<Optional<WhyResponse>>> futures = events.stream()
                    .map(event -> CompletableFuture.supplyAsync(() -> {
                        try {
                            return Optional.ofNullable(whyEngineService.analyze(event));
                        } catch (Exception e) {
                            log.error("分析事件发生异常, eventId={}: {}", event.getEventId(), e.getMessage(), e);
                            return Optional.<WhyResponse>empty();
                        }
                    }, executor))
                    .toList();

            return futures.stream()
                    .map(CompletableFuture::join)
                    .filter(Optional::isPresent)
                    .map(Optional::get)
                    .toList();
        }
    }

    private String computeSeverityDistribution(List<MarketEvent> events) {
        Map<String, Integer> dist = new HashMap<>();
        dist.put("CRITICAL", 0);
        dist.put("HIGH", 0);
        dist.put("MEDIUM", 0);
        dist.put("LOW", 0);

        // 默认将这些拉取的告警归为 HIGH，因为是从 MySQL 中过滤出来的 HIGH/CRITICAL
        // 我们可以根据事件本身进一步做判断或解析
        for (MarketEvent event : events) {
            if (event.getMessage().contains("CRITICAL") || event.getMessage().contains("严重")) {
                dist.put("CRITICAL", dist.get("CRITICAL") + 1);
            } else {
                dist.put("HIGH", dist.get("HIGH") + 1);
            }
        }

        try {
            return objectMapper.writeValueAsString(dist);
        } catch (Exception e) {
            return "{\"HIGH\":" + events.size() + "}";
        }
    }

    private NarrativeReportResult aggregateAndGenerateMarkdown(
            String type, List<WhyResponse> analyses, String severityDistributionJson) {

        String reportId = "rep-" + type.toLowerCase() + "-" + System.currentTimeMillis();
        String title = "DAILY".equalsIgnoreCase(type) ? "加密货币市场异常每日叙事性分析报告" : "加密货币市场异常每周叙事性深度报告";

        // 拼接各个 WhyResponse 的核心摘要
        StringBuilder factsBuilder = new StringBuilder();
        for (int i = 0; i < analyses.size(); i++) {
            WhyResponse response = analyses.get(i);
            factsBuilder.append(String.format("### 异动事件 %d: %s (关联ID: %s)\n", i + 1, response.getCorrelationId(), response.getCorrelationId()));
            factsBuilder.append(String.format("- **核心摘要**: %s\n", response.getSummary()));
            if (response.getDrivers() != null && !response.getDrivers().isEmpty()) {
                factsBuilder.append("- **关键驱动因素**:\n");
                for (WhyResponse.Driver d : response.getDrivers()) {
                    factsBuilder.append(String.format("  * %s (置信度: %.2f)\n", d.getClaim(), d.getConfidence()));
                }
            }
            factsBuilder.append("\n");
        }

        String markdownContent = null;
        String executiveSummary = "无重要市场异常异动";

        if (cognitionProperties.isEnabled()) {
            try {
                String targetUrl = cognitionProperties.getPythonEngineUrl() + "/api/cognition/report/aggregate";
                log.info("代理请求 Python FastAPI 报告聚合端点: {}", targetUrl);

                ReportAggregateRequestDto requestDto = ReportAggregateRequestDto.builder()
                        .reportType(type.toUpperCase())
                        .analyses(analyses)
                        .severityDistributionJson(severityDistributionJson)
                        .build();

                String jsonPayload = objectMapper.writeValueAsString(requestDto);

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(targetUrl))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(30))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 200) {
                    ReportAggregateResponseDto responseDto = objectMapper.readValue(response.body(), ReportAggregateResponseDto.class);
                    markdownContent = responseDto.getMarkdownContent();
                    executiveSummary = responseDto.getExecutiveSummary();
                    log.info("Python FastAPI 报告聚合成功");
                } else {
                    log.warn("Python 报告聚合返回非 200 状态码: {}", response.statusCode());
                }
            } catch (Exception e) {
                log.error("大模型生成整合报告失败，触发规则化模板降级: {}", e.getMessage(), e);
            }
        }

        if (markdownContent == null) {
            markdownContent = buildFallbackMarkdownReport(title, factsBuilder.toString());
            executiveSummary = "市场异动分析模板降级汇总报告。";
        }

        return NarrativeReportResult.builder()
                .reportId(reportId)
                .reportType(type.toUpperCase())
                .title(title)
                .content(markdownContent)
                .summary(executiveSummary)
                .severityDistributionJson(severityDistributionJson)
                .build();
    }

    private String buildFallbackMarkdownReport(String title, String facts) {
        return "# " + title + "\n\n" +
                "## 1. 宏观执行摘要 (Executive Summary)\n" +
                "本报告为大模型网关不可用时自动触发的规则化降级本地报告。主要汇总了在此期间发生的多次市场异动因果链。\n\n" +
                "## 2. 局部异动因果详情\n" +
                facts + "\n" +
                "## 3. 防御性安全风控建议\n" +
                "- 鉴于模型暂时处于规则降级模式，建议风控端以保守运行为主，适当调宽套利监控阈值，避免误报。\n" +
                "- 密切监视高频偏置与流动性衰退指标。\n";
    }

    private NarrativeReportResult saveEmptyReport(String type) {
        String reportId = "rep-empty-" + type.toLowerCase() + "-" + System.currentTimeMillis();
        String title = "DAILY".equalsIgnoreCase(type) ? "加密货币市场每日报告 (未发现异常)" : "加密货币市场每周报告 (未发现异常)";
        String emptyMarkdown = "# " + title + "\n\n在过去的监控周期内，系统未检测到任何 HIGH/CRITICAL 等级的高危异常告警或套利偏置事件。市场运行符合常态化基准配置。";
        NarrativeReportResult result = NarrativeReportResult.builder()
                .reportId(reportId)
                .reportType(type.toUpperCase())
                .title(title)
                .content(emptyMarkdown)
                .summary("市场状态平稳，未产生异常高危警报。")
                .severityDistributionJson("{\"CRITICAL\":0,\"HIGH\":0,\"MEDIUM\":0,\"LOW\":0}")
                .build();
        saveReportToClickHouse(result);
        return result;
    }

    private void saveReportToClickHouse(NarrativeReportResult report) {
        String sql = "INSERT INTO cog_narrative_reports (report_id, report_type, title, content, summary, severity_distribution, generated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try {
            clickHouseJdbcTemplate.update(sql,
                    report.getReportId(),
                    report.getReportType(),
                    report.getTitle(),
                    report.getContent(),
                    report.getSummary(),
                    report.getSeverityDistributionJson(),
                    java.sql.Timestamp.valueOf(LocalDateTime.now())
            );
            log.info("叙事报告落库 ClickHouse 成功: reportId={}", report.getReportId());
        } catch (Exception e) {
            log.error("保存叙事报告到 ClickHouse 失败: {}", e.getMessage(), e);
        }
    }

    @lombok.Data
    @lombok.Builder
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class ReportAggregateRequestDto {
        private String reportType;
        private List<WhyResponse> analyses;
        private String severityDistributionJson;
    }

    @lombok.Data
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class ReportAggregateResponseDto {
        private String markdownContent;
        private String executiveSummary;
    }
}
