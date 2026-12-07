package com.crypto.api.service;

import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 线性信号推断共用的在线特征预处理契约。
 *
 * <p>公式必须与 {@code tools/model/train_signal_model.py} 保持一致；契约变更时同步更新
 * {@link #SCHEMA_VERSION}，并重新生成特征摘要。</p>
 */
public final class SignalFeaturePreprocessor {

    public static final String SCHEMA_VERSION = "signal-feature-preprocess";
    public static final String FEATURE_SPEC_DIGEST = TechnicalFeatureSnapshotFactory.MODEL_FEATURE_SPEC_DIGEST;
    public static final List<String> FEATURE_NAMES = List.of(
            "normalizedRsi",
            "normalizedMacdRatio",
            "normalizedRealizedVolatility",
            "trendBias"
    );

    private static final Set<String> BULLISH_TRENDS = Set.of("BULLISH", "UP", "LONG", "BUY", "上涨", "多头");
    private static final Set<String> BEARISH_TRENDS = Set.of("BEARISH", "DOWN", "SHORT", "SELL", "下跌", "空头");
    private static final Set<String> NEUTRAL_TRENDS = Set.of("NEUTRAL", "FLAT", "SIDEWAYS", "中性", "横盘");

    private SignalFeaturePreprocessor() {
    }

    public static FeatureVector fromRaw(double rsi, double macdRatio, double realizedVolatility, String trend) {
        return new FeatureVector(
                normalizeRsi(rsi),
                normalizeMacdRatio(macdRatio),
                normalizeRealizedVolatility(realizedVolatility),
                trendBias(trend));
    }

    public static double normalizeRsi(double rsi) {
        if (!Double.isFinite(rsi) || rsi < 0.0d || rsi > 100.0d) {
            throw new IllegalArgumentException("rsi14 must be finite and within [0, 100]");
        }
        return sigmoid((rsi - 50.0d) / 20.0d);
    }

    public static double normalizeMacdRatio(double macdRatio) {
        if (!Double.isFinite(macdRatio)) {
            throw new IllegalArgumentException("macdRatio must be finite");
        }
        return Math.tanh(macdRatio / 0.005d);
    }

    public static double normalizeRealizedVolatility(double realizedVolatility) {
        if (!Double.isFinite(realizedVolatility) || realizedVolatility < 0.0d) {
            throw new IllegalArgumentException("realizedVolatility20 must be finite and non-negative");
        }
        return 1.0d - 1.0d / (1.0d + realizedVolatility / 0.02d);
    }

    public static double trendBias(String trend) {
        String normalized = trend == null ? "" : trend.trim().toUpperCase(Locale.ROOT);
        if (BULLISH_TRENDS.contains(normalized)) {
            return 0.5d;
        }
        if (BEARISH_TRENDS.contains(normalized)) {
            return -0.5d;
        }
        if (NEUTRAL_TRENDS.contains(normalized)) return 0.0d;
        throw new IllegalArgumentException("trend must identify a measured direction");
    }

    private static double sigmoid(double value) {
        return 1.0d / (1.0d + Math.exp(-value));
    }

    public record FeatureVector(
            double normalizedRsi,
            double normalizedMacdRatio,
            double normalizedRealizedVolatility,
            double trendBias) {

        public float[] toFloatArray() {
            return new float[] {
                    (float) normalizedRsi,
                    (float) normalizedMacdRatio,
                    (float) normalizedRealizedVolatility,
                    (float) trendBias
            };
        }
    }
}
