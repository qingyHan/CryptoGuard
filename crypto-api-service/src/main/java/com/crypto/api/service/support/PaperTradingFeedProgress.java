package com.crypto.api.service.support;

/** 恢复进度随账户持久化；历史没有记录时保持 null，不能推断为已同步。 */
public record PaperTradingFeedProgress(
        Status status,
        Reason reason,
        long evaluatedAt,
        long targetBarTimestamp,
        Long nextBarTimestamp,
        int processedBars,
        int recoveredBars,
        long totalRecoveredBars,
        Long lastRecoveryAt,
        Long lastRecoveryFrom,
        Long lastRecoveryTo) {

    public PaperTradingFeedProgress {
        if (status == null || processedBars < 0 || recoveredBars < 0 || recoveredBars > processedBars
                || totalRecoveredBars < recoveredBars || evaluatedAt <= 0 || targetBarTimestamp <= 0) {
            throw new IllegalStateException("Persisted paper trading feed progress is invalid");
        }
    }

    public enum Status { CURRENT, RECOVERING, WAITING, GAP }

    public enum Reason {
        NO_NEW_BAR, NO_CLOSED_BAR, MISSING_BAR, INSUFFICIENT_HISTORY,
        CURSOR_MISALIGNED, CURSOR_AHEAD, ACCOUNT_INTERVAL_MISMATCH, UNSUPPORTED_STRATEGY
    }
}
