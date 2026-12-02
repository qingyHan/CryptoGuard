package com.crypto.cognition.caselib.model;

import java.time.LocalDateTime;

/** 完整 30/120 分钟窗口的后验；windowEnd 是实际采用窗口的排他 UTC 终点。 */
public record CaseOutcome(double return30m, double return2h, double maxDrawdown30m, double maxDrawdown2h,
                          LocalDateTime windowEnd) {
    public CaseOutcome {
        if (windowEnd == null || !Double.isFinite(return30m) || !Double.isFinite(return2h)
                || !Double.isFinite(maxDrawdown30m) || !Double.isFinite(maxDrawdown2h)) {
            throw new IllegalArgumentException("case_outcome_invalid");
        }
    }
}
