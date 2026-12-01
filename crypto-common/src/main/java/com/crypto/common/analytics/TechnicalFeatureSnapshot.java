package com.crypto.common.analytics;

import com.crypto.common.lineage.SourceRevision;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 已测量特征及其输入身份；计算时间不代表数据修订顺序。 */
public record TechnicalFeatureSnapshot(
        String stdSymbol,
        String timeframe,
        LocalDateTime ts,
        BigDecimal rsi,
        BigDecimal macd,
        BigDecimal vol,
        Trend trend,
        String featureVersion,
        LocalDateTime sourceWindowStart,
        LocalDateTime sourceWindowEnd,
        int lookbackBars,
        String featureSetHash,
        BigDecimal macdRatio,
        BigDecimal realizedVolatility20,
        LocalDateTime closedAt,
        LocalDateTime availableAt,
        String featureSpecDigest,
        @JsonSerialize(contentUsing = ToStringSerializer.class) List<Long> sourceRevisions) implements Serializable {

    private static final long serialVersionUID = 1L;

    public TechnicalFeatureSnapshot {
        if (sourceRevisions == null || sourceRevisions.size() != lookbackBars) {
            throw new IllegalArgumentException("Feature snapshot requires one revision per input candle");
        }
        sourceRevisions = List.copyOf(sourceRevisions);
        sourceRevisions.forEach(SourceRevision::requirePositive);
        if (stdSymbol == null || stdSymbol.isBlank() || timeframe == null || timeframe.isBlank() || ts == null
                || rsi == null || rsi.signum() < 0 || rsi.compareTo(BigDecimal.valueOf(100)) > 0
                || macd == null || vol == null || vol.signum() < 0 || trend == null
                || featureVersion == null || featureVersion.isBlank()
                || sourceWindowStart == null || sourceWindowEnd == null || lookbackBars <= 0
                || featureSetHash == null || featureSetHash.isBlank()
                || macdRatio == null || realizedVolatility20 == null || realizedVolatility20.signum() < 0
                || closedAt == null || availableAt == null || availableAt.isBefore(closedAt)
                || sourceWindowStart.isAfter(ts) || !sourceWindowEnd.equals(closedAt)
                || featureSpecDigest == null || featureSpecDigest.isBlank()) {
            throw new IllegalArgumentException("Feature snapshot requires measured values and complete provenance");
        }
    }

    public enum Trend {
        UP, DOWN, FLAT
    }
}
