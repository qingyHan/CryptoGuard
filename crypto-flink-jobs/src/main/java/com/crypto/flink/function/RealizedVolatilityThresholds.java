package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/**
 * Rolling realized-volatility helpers for adaptive alert thresholds.
 */
public final class RealizedVolatilityThresholds {

    private static final double QUIET_VOL_ANCHOR_PCT = 0.50;
    private static final double MIN_THRESHOLD_MULTIPLIER = 0.50;
    private static final double MAX_THRESHOLD_MULTIPLIER = 3.00;

    private RealizedVolatilityThresholds() {
    }

    public static double adaptiveThresholdPct(double staticThresholdPct,
                                              double realizedVolatilityPct,
                                              boolean enabled) {
        if (!enabled) {
            return staticThresholdPct;
        }
        double raw = staticThresholdPct + realizedVolatilityPct - QUIET_VOL_ANCHOR_PCT;
        double min = staticThresholdPct * MIN_THRESHOLD_MULTIPLIER;
        double max = staticThresholdPct * MAX_THRESHOLD_MULTIPLIER;
        return Math.max(min, Math.min(max, raw));
    }

    public static double realizedVolatilityPct(List<KlineData> klines) {
        if (klines == null || klines.size() < 2) {
            return 0.0d;
        }
        List<KlineData> ordered = klines.stream()
                .filter(k -> k != null && k.getClose() != null && k.getClose().compareTo(BigDecimal.ZERO) > 0)
                .sorted(Comparator.comparing(RealizedVolatilityThresholds::eventTime,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (ordered.size() < 2) {
            return 0.0d;
        }

        double sumSquares = 0.0d;
        int count = 0;
        for (int i = 1; i < ordered.size(); i++) {
            double prev = ordered.get(i - 1).getClose().doubleValue();
            double curr = ordered.get(i).getClose().doubleValue();
            if (prev <= 0.0d || curr <= 0.0d) {
                continue;
            }
            double logReturn = Math.log(curr / prev);
            sumSquares += logReturn * logReturn;
            count++;
        }
        return count == 0 ? 0.0d : Math.sqrt(sumSquares) * 100.0d;
    }

    private static LocalDateTime eventTime(KlineData kline) {
        if (kline.getCloseTime() != null) {
            return kline.getCloseTime();
        }
        return kline.getOpenTime();
    }
}
