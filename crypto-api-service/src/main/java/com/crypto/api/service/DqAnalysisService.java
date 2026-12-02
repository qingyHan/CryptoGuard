package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.common.utils.MonitoringUtils;
import com.crypto.common.utils.SymbolUtils;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** DQ 分析读侧：趋势汇总与控制面投影，不参与处置计划的生成和执行。 */
@Service
public class DqAnalysisService {

    private static final int SUMMARY_HOURS = 24;
    private static final int TOP_REASON_LIMIT = 5;
    private static final int AUDIT_HISTORY_LIMIT = 10;

    private final ClickHouseRepository repository;
    private final DqIncidentMonitorService incidentMonitor;

    public DqAnalysisService(ClickHouseRepository repository, DqIncidentMonitorService incidentMonitor) {
        this.repository = repository;
        this.incidentMonitor = incidentMonitor;
    }

    public Map<String, Object> qualityReport(int limit, boolean includeOperatorDetails) {
        int safeLimit = boundedLimit(limit);
        List<Map<String, Object>> dqTrend = repository.queryDqMetrics(safeLimit);
        List<Map<String, Object>> sourceTrend = repository.querySourceHealthMetrics(safeLimit);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("avgDqScore", averageNonNegativeOf(dqTrend, "avg_score"));
        data.put("avgMissingRate", averageNonNegativeOf(dqTrend, "missing_rate"));
        data.put("avgCoverage", averageNonNegativeOf(dqTrend, "coverage"));
        data.put("avgOutlierRate", averageNonNegativeOf(dqTrend, "outlier_rate"));
        data.put("avgSourceCoverage", averageNonNegativeOf(sourceTrend, "global_coverage"));
        data.put("latestDq", dqTrend.isEmpty() ? Map.of() : dqTrend.getFirst());
        data.put("latestSourceHealth", sourceTrend.isEmpty() ? Map.of() : sourceTrend.getFirst());
        data.put("dqTrend", dqTrend);
        data.put("sourceTrend", sourceTrend);
        data.put("quarantineSummary", repository.queryDqQuarantineSummary(SUMMARY_HOURS));
        data.put("quarantineReasons", repository.queryDqQuarantineReasonSummary(SUMMARY_HOURS, TOP_REASON_LIMIT));
        data.putAll(controlSections(includeOperatorDetails));
        data.put("timestamp", System.currentTimeMillis());
        return data;
    }

    public Map<String, Object> quarantine(String symbol, String exchange, String reasonCode, int limit,
            boolean includeOperatorDetails) {
        String dbSymbol = symbol == null || symbol.isBlank() ? null : SymbolUtils.normalizeSymbol(symbol);
        List<Map<String, Object>> items = repository.queryDqQuarantineEvents(
                dbSymbol, exchange, reasonCode, boundedLimit(limit));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("symbol", symbol == null ? "" : symbol);
        data.put("exchange", exchange == null ? "" : exchange);
        data.put("reasonCode", reasonCode == null ? "" : reasonCode);
        data.put("summary", repository.queryDqQuarantineSummary(SUMMARY_HOURS));
        data.put("topReasons", repository.queryDqQuarantineReasonSummary(SUMMARY_HOURS, TOP_REASON_LIMIT));
        data.putAll(controlSections(includeOperatorDetails));
        data.put("items", items);
        return data;
    }

    private Map<String, Object> controlSections(boolean includeOperatorDetails) {
        var incident = incidentMonitor.getCurrentSnapshot();
        var remediation = incidentMonitor.getCurrentRemediationPlan();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("incident", incident);
        data.put("remediation", remediation);
        // 派生报告复用本次读到的事实；不再次读取可能已被更新的控制键。
        data.put("gapReport", DqIncidentGapReportPayloads.gapReport(incident, remediation, System.currentTimeMillis()));
        data.put("remediationHistory", incidentMonitor.getRecentRemediationAudits(AUDIT_HISTORY_LIMIT));
        data.put("manualOverride", incidentMonitor.getCurrentManualOverride());
        data.put("manualOverrideHistory", incidentMonitor.getRecentManualOverrideAudits(AUDIT_HISTORY_LIMIT));
        data.put("acknowledgement", incidentMonitor.getCurrentAcknowledgement());
        data.put("acknowledgementHistory", incidentMonitor.getRecentAcknowledgementAudits(AUDIT_HISTORY_LIMIT));
        data.put("lifecycleHistory", incidentMonitor.getRecentIncidentLifecycleAudits(AUDIT_HISTORY_LIMIT));
        if (!includeOperatorDetails) {
            for (String section : List.of("remediationHistory", "manualOverride", "manualOverrideHistory",
                    "acknowledgement", "acknowledgementHistory", "lifecycleHistory")) {
                data.put(section, DqOperatorDetails.withoutOperatorDetails(data.get(section)));
            }
        }
        return data;
    }

    private static int boundedLimit(int limit) {
        return Math.max(10, Math.min(limit, 500));
    }

    private static Double averageNonNegativeOf(List<Map<String, Object>> rows, String field) {
        var average = rows.stream()
                .map(row -> MonitoringUtils.toNullableDouble(row.get(field)))
                .filter(Objects::nonNull)
                .filter(value -> value >= 0)
                .mapToDouble(Double::doubleValue)
                .average();
        return average.isPresent() ? average.getAsDouble() : null;
    }
}
