package com.crypto.cognition.report;

import lombok.Builder;
import lombok.Value;

/**
 * 叙事报告生成结果数据类。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Value
@Builder
public class NarrativeReportResult {
    String reportId;
    String reportType;
    String title;
    String content;
    String summary;
    String severityDistributionJson;
}
