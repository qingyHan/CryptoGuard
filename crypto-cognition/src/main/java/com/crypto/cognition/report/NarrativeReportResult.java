package com.crypto.cognition.report;

import com.crypto.cognition.evidence.model.CaseReader;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;

/**
 * 叙事报告生成结果数据类。
 */
@Value
@Builder
public class NarrativeReportResult {
    public static final String CONTRACT_VERSION = "narrative-report-v2";
    public static final int MAX_ALERTS = 200;

    public enum AggregationMode { EMPTY, SIDECAR, DETERMINISTIC_FALLBACK }

    String reportId;
    NarrativeReportType reportType;
    CaseReader reader;
    LocalDateTime windowStart;
    LocalDateTime windowEnd;
    LocalDateTime generatedAt;
    int alertCount;
    boolean truncated;
    AggregationMode aggregationMode;
    String title;
    String content;
    String summary;
    String severityDistributionJson;
}
