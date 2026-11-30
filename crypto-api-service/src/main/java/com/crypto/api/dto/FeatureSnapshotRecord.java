package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 特征快照记录
 */
public record FeatureSnapshotRecord(
        String stdSymbol,
        String timeframe,
        LocalDateTime ts,
        BigDecimal rsi,
        BigDecimal macd,
        BigDecimal vol,
        String trend,
        String featureVersion,
        LocalDateTime sourceWindowStart,
        LocalDateTime sourceWindowEnd,
        int lookbackBars,
        String featureSetHash,
        BigDecimal macdRatio,
        BigDecimal realizedVolatility20,
        LocalDateTime closedAt,
        LocalDateTime availableAt,
        String featureSpecDigest) {

    public FeatureSnapshotRecord {
        if (stdSymbol == null || stdSymbol.isBlank() || timeframe == null || timeframe.isBlank() || ts == null
                || rsi == null || rsi.signum() < 0 || rsi.compareTo(BigDecimal.valueOf(100)) > 0
                || macd == null || vol == null || vol.signum() < 0
                || trend == null || trend.isBlank() || featureVersion == null || featureVersion.isBlank()
                || sourceWindowStart == null || sourceWindowEnd == null || lookbackBars <= 0
                || featureSetHash == null || featureSetHash.isBlank() || closedAt == null || availableAt == null) {
            throw new IllegalArgumentException("Feature snapshot requires complete measured values and provenance");
        }
    }
}
