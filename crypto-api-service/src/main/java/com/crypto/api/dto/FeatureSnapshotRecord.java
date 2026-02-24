package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 特征快照记录
 */
public record FeatureSnapshotRecord(
        String stdSymbol,
        LocalDateTime ts,
        BigDecimal rsi,
        BigDecimal macd,
        BigDecimal vol,
        String trend) {
}

