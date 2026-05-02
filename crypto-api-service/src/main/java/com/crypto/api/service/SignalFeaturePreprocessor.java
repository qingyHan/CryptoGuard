package com.crypto.api.service;

import java.util.Locale;
import java.util.Set;

/**
 * Shared online feature preprocessing contract for baseline and ONNX signal inference.
 *
 * <p>The formulas intentionally mirror {@code tools/model/train_signal_model.py}.
 * Keep both sides in sync and update {@link #SCHEMA_VERSION} whenever the contract changes.</p>
 */
public final class SignalFeaturePreprocessor {

    public static final String SCHEMA_VERSION = "signal-feature-preprocess-v2";
    public static final String[] FEATURE_NAMES = {
            "normalizedRsi",
            "normalizedMacd",
            "normalizedVol",
            "trendBias"
    };

    private static final Set<String> BULLISH_TRENDS = Set.of("BULLISH", "UP", "LONG", "BUY", "上涨", "多头");
    private static final Set<String> BEARISH_TRENDS = Set.of("BEARISH", "DOWN", "SHORT", "SELL", "下跌", "空头");

    private SignalFeaturePreprocessor() {
    }

    public static FeatureVector fromRaw(double rsi, double macd, double vol, String trend) {
        return new FeatureVector(
                normalizeRsi(rsi),
                normalizeMacd(macd),
                normalizeVol(vol),
                trendBias(trend));
    }

    public static double normalizeRsi(double rsi) {
        if (Double.isNaN(rsi) || Double.isInfinite(rsi)) {
            return 0.5d;
        }
        return sigmoid((rsi - 50.0d) / 20.0d);
    }

    public static double normalizeMacd(double macd) {
        if (Double.isNaN(macd) || Double.isInfinite(macd)) {
            return 0.0d;
        }
        return Math.tanh(macd / 0.005d);
    }

    public static double normalizeVol(double vol) {
        if (Double.isNaN(vol) || Double.isInfinite(vol)) {
            return 0.0d;
        }
        double safeVol = Math.max(vol, 0.0d);
        return 1.0d - 1.0d / (1.0d + safeVol / 0.02d);
    }

    public static double trendBias(String trend) {
        String normalized = trend == null ? "" : trend.trim().toUpperCase(Locale.ROOT);
        if (BULLISH_TRENDS.contains(normalized)) {
            return 0.5d;
        }
        if (BEARISH_TRENDS.contains(normalized)) {
            return -0.5d;
        }
        return 0.0d;
    }

    private static double sigmoid(double value) {
        return 1.0d / (1.0d + Math.exp(-value));
    }

    public record FeatureVector(
            double normalizedRsi,
            double normalizedMacd,
            double normalizedVol,
            double trendBias) {

        public float[] toFloatArray() {
            return new float[] {
                    (float) normalizedRsi,
                    (float) normalizedMacd,
                    (float) normalizedVol,
                    (float) trendBias
            };
        }
    }
}
