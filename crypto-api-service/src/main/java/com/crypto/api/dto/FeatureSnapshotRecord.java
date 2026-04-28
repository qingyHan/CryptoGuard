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
        String featureSetHash) {

    public FeatureSnapshotRecord(
            String stdSymbol,
            LocalDateTime ts,
            BigDecimal rsi,
            BigDecimal macd,
            BigDecimal vol,
            String trend) {
        this(stdSymbol, "1m", ts, rsi, macd, vol, trend, "technical-1m-v1", null, ts, 0, "");
    }

    public FeatureSnapshotRecord(
            String stdSymbol,
            LocalDateTime ts,
            BigDecimal rsi,
            BigDecimal macd,
            BigDecimal vol,
            String trend,
            String featureVersion,
            LocalDateTime sourceWindowStart,
            LocalDateTime sourceWindowEnd,
            int lookbackBars,
            String featureSetHash) {
        this(stdSymbol, "1m", ts, rsi, macd, vol, trend, featureVersion, sourceWindowStart, sourceWindowEnd,
                lookbackBars, featureSetHash);
    }
}
