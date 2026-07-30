package com.crypto.api.service.support;

/**
 * [P5-A4] 模拟盘 decision trace id 生成器。
 *
 * <p><b>跨端契约</b>：必须与前端 {@code PaperTradingWorkspace.vue} 的
 * {@code buildPaperTradingDecisionTraceId} 逐字符一致，否则同一账户的建议事件会在
 * {@code ads_decision_trace_event} 中裂成两条 trace。格式：
 * {@code paper:{accountId}:{symbol}:{interval}:{triggerTimestamp}:{signalSource}:{signal}}；
 * 各段 trim 后将 {@code [^A-Za-z0-9_.-]} 替换为 {@code _}，空值/空串/替换后为空 → {@code UNSPECIFIED}。
 * 改动此格式必须同步前端并重刷相关 characterization tests。</p>
 */
public final class PaperTradingDecisionTrace {

    private PaperTradingDecisionTrace() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    public static String buildTraceId(String accountId, String symbol, String interval,
            Long triggerTimestamp, String signalSource, String signal) {
        return String.join(":",
                "paper",
                normalizePart(accountId),
                normalizePart(symbol),
                normalizePart(interval),
                normalizePart(triggerTimestamp == null ? null : String.valueOf(triggerTimestamp)),
                normalizePart(signalSource),
                normalizePart(signal == null || signal.isBlank() ? "UNSPECIFIED" : signal));
    }

    private static String normalizePart(String value) {
        if (value == null || value.isEmpty()) {
            return "UNSPECIFIED";
        }
        String normalized = value.trim().replaceAll("[^A-Za-z0-9_.-]", "_");
        return normalized.isEmpty() ? "UNSPECIFIED" : normalized;
    }
}
