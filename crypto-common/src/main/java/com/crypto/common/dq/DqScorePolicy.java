package com.crypto.common.dq;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 交易事件的数据质量评分策略。
 * <p>
 * 采集端与 DWD 端必须调用同一实现。DWD 只在历史/旁路事件缺少分数时补算，
 * 使用更保守的补算档位；两套档位的阈值和舍入均在此处集中维护，避免代码分叉。
 * </p>
 */
public final class DqScorePolicy {

    private static final long LATENCY_HIGH_MS = 2_000L;
    private static final long LATENCY_MEDIUM_MS = 1_000L;
    private static final long LATENCY_LOW_MS = 500L;
    private static final BigDecimal PENALTY_HIGH = new BigDecimal("0.30");
    private static final BigDecimal PENALTY_MEDIUM = new BigDecimal("0.20");
    private static final BigDecimal PENALTY_LOW = new BigDecimal("0.10");
    private static final BigDecimal FALLBACK_PENALTY_HIGH = new BigDecimal("0.60");
    private static final BigDecimal FALLBACK_PENALTY_MEDIUM = new BigDecimal("0.35");
    private static final BigDecimal FALLBACK_PENALTY_LOW = new BigDecimal("0.15");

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
     * 因此不能使用采集端的宽松档位，否则绕过采集端即可得到偏高信任度。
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
        // 采集侧分数缺失本身就是质量信号；即使没有延迟证据，补算值也不得
        // 回到满信任，否则绕过采集端即可静默得到 1.0000。
        BigDecimal penalty;
        if (latency > LATENCY_HIGH_MS) {
            penalty = conservativeFallback ? FALLBACK_PENALTY_HIGH : PENALTY_HIGH;
        } else if (latency > LATENCY_MEDIUM_MS) {
            penalty = conservativeFallback ? FALLBACK_PENALTY_MEDIUM : PENALTY_MEDIUM;
        } else if (latency > LATENCY_LOW_MS || conservativeFallback) {
            penalty = conservativeFallback ? FALLBACK_PENALTY_LOW : PENALTY_LOW;
        } else {
            penalty = BigDecimal.ZERO;
        }
        BigDecimal score = BigDecimal.ONE.subtract(penalty);
        return score.max(BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
    }
}
