package com.crypto.cognition.report;

import java.time.LocalDateTime;

public enum NarrativeReportType {
    DAILY(1, "每日"), WEEKLY(7, "每周");

    private final int days;
    private final String label;

    NarrativeReportType(int days, String label) {
        this.days = days;
        this.label = label;
    }

    public LocalDateTime windowStart(LocalDateTime end) {
        return end.minusDays(days);
    }

    public String title() {
        return "订阅账户可见高危告警" + label + "报告";
    }
}
