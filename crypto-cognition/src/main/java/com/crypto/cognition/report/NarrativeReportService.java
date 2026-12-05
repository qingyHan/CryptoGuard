package com.crypto.cognition.report;

import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.port.outbound.NarrativeReportStore;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.utils.DateTimeUtil;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Capability.REPORT_AGGREGATE;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Reason;

/** 按订阅者可见告警生成日报/周报；存储故障和追因失败不能变成平稳市场报告。 */
@Service
@Slf4j
public class NarrativeReportService {
    private static final int MAX_ANALYSIS_THREADS = 8;

    private final WhyEngineService whyEngineService;
    private final NarrativeReportStore store;
    private final ObjectMapper mapper;
    private final CognitionSidecarGateway sidecarGateway;
    private final CognitionSidecarOutcomeRecorder outcomes;

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "出站网关由容器管理并按设计共享；服务不修改或向外暴露该引用")
    public NarrativeReportService(WhyEngineService whyEngineService, NarrativeReportStore store,
                                  ObjectMapper mapper, CognitionSidecarGateway sidecarGateway,
                                  CognitionSidecarOutcomeRecorder outcomes) {
        this.whyEngineService = whyEngineService;
        this.store = store;
        this.mapper = mapper.copy();
        this.sidecarGateway = sidecarGateway;
        this.outcomes = outcomes;
    }

    public NarrativeReportResult generateReport(NarrativeReportType type, CaseReader reader,
                                                CognitionRequestBudget budget) {
        Objects.requireNonNull(type, "report_type_required");
        Objects.requireNonNull(reader, "report_reader_required");
        LocalDateTime end = DateTimeUtil.nowUtc().truncatedTo(ChronoUnit.MILLIS);
        LocalDateTime start = type.windowStart(end);
        budget.requireTime();
        var window = store.readAlerts(reader, start, end, NarrativeReportResult.MAX_ALERTS);
        budget.requireTime();
        if (window.events().size() > NarrativeReportResult.MAX_ALERTS) {
            throw new IllegalStateException("report_alert_limit_exceeded");
        }
        for (MarketEvent event : window.events()) {
            if (event.getCaseReference() == null || !reader.equals(event.getCaseReader())
                    || !reader.canRead(event.getCaseReference(), event.getCaseOwnerId())
                    || event.getTriggerTime() == null || event.getTriggerTime().isBefore(start)
                    || !event.getTriggerTime().isBefore(end)
                    || !(AlertSeverity.HIGH.name().equals(event.getSeverity())
                         || AlertSeverity.CRITICAL.name().equals(event.getSeverity()))) {
                throw new IllegalStateException("report_alert_scope_invalid");
            }
        }
        String distribution = severityDistribution(window.events());
        ReportContent content;
        if (window.events().isEmpty()) {
            if (window.truncated()) throw new IllegalStateException("report_empty_window_truncated");
            content = new ReportContent("该订阅账户可见范围和统计窗口内未查到 HIGH/CRITICAL 告警。",
                    "当前订阅范围内未查到高危告警。", NarrativeReportResult.AggregationMode.EMPTY);
        } else {
            var analyses = analyze(window.events(), budget);
            content = budget.run(() -> aggregate(type, analyses, distribution, start, end, window.truncated(), budget));
        }
        String coverage = "> 范围：订阅账户可见的 HIGH/CRITICAL 告警。\n> 统计窗口（UTC）："
                + DateTimeUtil.formatUtcInstant(start) + " 至 " + DateTimeUtil.formatUtcInstant(end)
                + "，左闭右开；本次纳入 " + window.events().size() + " 条。"
                + (window.truncated() ? "已超过查询上限，仅纳入窗口内最新的 " + NarrativeReportResult.MAX_ALERTS + " 条。" : "")
                + "\n\n";
        var result = NarrativeReportResult.builder().reportId("rep-" + UUID.randomUUID())
                .reportType(type).reader(reader).windowStart(start).windowEnd(end).generatedAt(DateTimeUtil.nowUtc())
                .alertCount(window.events().size()).truncated(window.truncated()).aggregationMode(content.mode())
                .title(type.title()).content(coverage + content.markdown()).summary(content.summary())
                .severityDistributionJson(distribution).build();
        budget.requireTime();
        store.save(result, budget);
        budget.requireTime();
        return result;
    }

    private List<WhyResponse> analyze(List<MarketEvent> events, CognitionRequestBudget budget) {
        List<Callable<WhyResponse>> tasks = events.stream().<Callable<WhyResponse>>map(event -> () ->
                budget.run(() -> Objects.requireNonNull(whyEngineService.analyze(event), "report_analysis_unavailable")))
                .toList();
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(MAX_ANALYSIS_THREADS, tasks.size()));
        try {
            var futures = executor.invokeAll(tasks, budget.remainingNanos(), TimeUnit.NANOSECONDS);
            budget.requireTime();
            List<WhyResponse> analyses = new ArrayList<>(futures.size());
            for (Future<WhyResponse> future : futures) {
                if (future.isCancelled()) {
                    throw new CognitionRequestBudget.Expired();
                }
                analyses.add(future.get());
            }
            return List.copyOf(analyses);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CognitionRequestBudget.Expired(interrupted);
        } catch (ExecutionException analysisFailed) {
            if (analysisFailed.getCause() instanceof CognitionRequestBudget.Expired expired) {
                throw expired;
            }
            throw new IllegalStateException("report_analysis_failed", analysisFailed.getCause());
        } finally {
            // 已开始的 JDBC 调用可能不响应中断，不能让执行器关闭无限期阻塞调度器。
            executor.shutdownNow();
        }
    }

    private String severityDistribution(List<MarketEvent> events) {
        var counts = new LinkedHashMap<String, Integer>();
        counts.put(AlertSeverity.CRITICAL.name(), 0);
        counts.put(AlertSeverity.HIGH.name(), 0);
        for (MarketEvent event : events) counts.compute(event.getSeverity(), (key, count) -> count + 1);
        try {
            return mapper.writeValueAsString(counts);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("report_severity_serialization_failed", failure);
        }
    }

    private ReportContent aggregate(NarrativeReportType type, List<WhyResponse> analyses, String distribution,
                                    LocalDateTime start, LocalDateTime end, boolean truncated,
                                    CognitionRequestBudget budget) {
        Reason reason = Reason.DISABLED;
        if (sidecarGateway.isEnabled()) {
            reason = Reason.CALL_FAILED;
            try {
                var request = new ReportAggregateRequestDto(NarrativeReportResult.CONTRACT_VERSION, type.name(), analyses,
                        distribution, start, end, truncated);
                var response = sidecarGateway.post("/api/cognition/report/aggregate", request, ReportAggregateResponseDto.class);
                budget.requireTime();
                if (response != null && NarrativeReportResult.CONTRACT_VERSION.equals(response.contractVersion())
                        && response.markdownContent() != null && !response.markdownContent().isBlank()
                        && response.executiveSummary() != null && !response.executiveSummary().isBlank()
                        && (response.aggregationMode() == NarrativeReportResult.AggregationMode.SIDECAR
                            || response.aggregationMode() == NarrativeReportResult.AggregationMode.DETERMINISTIC_FALLBACK)) {
                    boolean fallback = response.aggregationMode() == NarrativeReportResult.AggregationMode.DETERMINISTIC_FALLBACK;
                    outcomes.record(REPORT_AGGREGATE, fallback ? DETERMINISTIC_FALLBACK : SIDECAR,
                            fallback ? Reason.CALL_FAILED : Reason.NONE);
                    return new ReportContent(response.markdownContent(), response.executiveSummary(), response.aggregationMode());
                }
                reason = Reason.INVALID_RESPONSE;
            } catch (CognitionRequestBudget.Expired expired) {
                throw expired;
            } catch (RuntimeException failure) {
                log.warn("叙事报告侧车聚合失败: reason={}", failure.getClass().getSimpleName());
            }
        }
        budget.requireTime();
        outcomes.record(REPORT_AGGREGATE, DETERMINISTIC_FALLBACK, reason);
        StringBuilder facts = new StringBuilder("# ").append(type.title())
                .append("\n\n模型聚合不可用，以下仅列出已获得的逐事件分析。\n\n");
        for (WhyResponse analysis : analyses) {
            facts.append("## ").append(analysis.getCorrelationId()).append("\n\n")
                    .append(analysis.getSummary()).append("\n\n");
            if (analysis.getDrivers() != null) {
                for (WhyResponse.Driver driver : analysis.getDrivers()) {
                    facts.append("- ").append(driver.getClaim()).append("\n");
                }
            }
        }
        facts.append("## 严重度分布\n\n```json\n").append(distribution).append("\n```\n");
        return new ReportContent(facts.toString(), "当前订阅范围的高危告警汇总；模型聚合不可用。",
                NarrativeReportResult.AggregationMode.DETERMINISTIC_FALLBACK);
    }

    private record ReportContent(String markdown, String summary, NarrativeReportResult.AggregationMode mode) { }

    public record ReportAggregateRequestDto(String contractVersion, String reportType, List<WhyResponse> analyses,
                                            String severityDistributionJson, LocalDateTime windowStart,
                                            LocalDateTime windowEnd, boolean truncated) {
        public ReportAggregateRequestDto {
            analyses = List.copyOf(analyses);
        }
    }

    public record ReportAggregateResponseDto(String contractVersion, String markdownContent, String executiveSummary,
                                             NarrativeReportResult.AggregationMode aggregationMode) { }
}
