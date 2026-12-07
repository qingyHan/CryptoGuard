package com.crypto.cognition.logging;

import java.time.LocalDateTime;

/** 通过预警访问校验后交给异步写入的决策反馈。 */
public record FeedbackEvent(
        String alertId,
        String symbol,
        LocalDateTime alertTime,
        LocalDateTime readTime,
        LocalDateTime decisionTime,
        DecisionAction decisionAction,
        String userFeedback,
        long tenantId
) {
    public FeedbackEvent {
        if (tenantId <= 0) {
            throw new IllegalArgumentException("Feedback requires a tenant");
        }
    }

    public enum DecisionAction {
        ACCEPT, REJECT, UNSURE, HOLD
    }
}
