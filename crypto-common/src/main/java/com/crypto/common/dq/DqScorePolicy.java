package com.crypto.common.dq;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 交易事件的数据质量评分策略。
 * <p>
 * 采集端与 DWD 端必须调用同一实现。DWD 只在历史/旁路事件缺少分数时补算，
 * 补算罚分加倍且有下限；罚分曲线和舍入均在此处集中维护，避免代码分叉。
 * </p>
 */
public final class DqScorePolicy {

    /** 此前不扣分。 */
    private static final long LATENCY_GRACE_MS = 500L;
    /** 第一段终点：罚分到 0.30（分数 0.7，即旧阶梯的最低档）。 */
    private static final long LATENCY_KNEE_MS = 2_000L;
    /** 第二段终点：罚分到 1（分数 0）。延迟两分钟的成交已不能当作实时行情。 */
    private static final long LATENCY_ZERO_MS = 120_000L;
    private static final BigDecimal PENALTY_AT_KNEE = new BigDecimal("0.30");
    private static final BigDecimal FALLBACK_MIN_PENALTY = new BigDecimal("0.15");
    private static final BigDecimal FALLBACK_PENALTY_FACTOR = new BigDecimal("2");

    private DqScorePolicy() {
    }

    /**
     * 计算 0 到 1 之间、固定四位小数的 DQ 分数。
     * 无效价格或数量返回 0；缺失延迟按 0ms 处理，因为事件契约允许该字段缺省。
     */
    public static BigDecimal score(BigDecimal price, BigDecimal quantity, Long latencyMs) {
        return score(price, quantity, latencyMs, false);
    }

    /**
     * 对缺少采集侧分数的旁路/历史事件进行保守补算。缺少原始 DQ 本身就是质量信号，
     * 因此不能使用采集端的罚分，否则绕过采集端即可得到偏高信任度。
     */
    public static BigDecimal fallbackScore(BigDecimal price, BigDecimal quantity, Long latencyMs) {
        return score(price, quantity, latencyMs, true);
    }

    private static BigDecimal score(
            BigDecimal price, BigDecimal quantity, Long latencyMs, boolean conservativeFallback) {
        if (price == null || price.signum() <= 0 || quantity == null || quantity.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        long latency = latencyMs == null ? 0L : Math.max(0L, latencyMs);
        BigDecimal penalty = latencyPenalty(latency);
        // 采集侧分数缺失本身就是质量信号；即使没有延迟证据，补算值也不得
        // 回到满信任，否则绕过采集端即可静默得到 1.0000。
        if (conservativeFallback) {
            penalty = penalty.multiply(FALLBACK_PENALTY_FACTOR).max(FALLBACK_MIN_PENALTY);
        }
        BigDecimal score = BigDecimal.ONE.subtract(penalty.min(BigDecimal.ONE));
        return score.max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
    }

    /**
     * 分段线性罚分（N-15）：500ms 内为 0；500ms→2s 线性升到 0.30；2s→120s 线性升到 1；之后为 1。
     * 延迟越大分越低，各段首尾相接，没有跳变，也不在 0.7 封底。
     */
    static BigDecimal latencyPenalty(long latencyMs) {
        if (latencyMs <= LATENCY_GRACE_MS) {
            return BigDecimal.ZERO;
        }
        if (latencyMs <= LATENCY_KNEE_MS) {
            return interpolate(latencyMs, LATENCY_GRACE_MS, LATENCY_KNEE_MS, BigDecimal.ZERO, PENALTY_AT_KNEE);
        }
        if (latencyMs <= LATENCY_ZERO_MS) {
            return interpolate(latencyMs, LATENCY_KNEE_MS, LATENCY_ZERO_MS, PENALTY_AT_KNEE, BigDecimal.ONE);
        }
        return BigDecimal.ONE;
    }

    private static BigDecimal interpolate(long x, long x0, long x1, BigDecimal y0, BigDecimal y1) {
        BigDecimal fraction = BigDecimal.valueOf(x - x0)
                .divide(BigDecimal.valueOf(x1 - x0), 10, RoundingMode.HALF_UP);
        return y0.add(y1.subtract(y0).multiply(fraction));
    }
}
