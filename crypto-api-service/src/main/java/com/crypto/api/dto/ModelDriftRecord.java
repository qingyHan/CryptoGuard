package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型漂移记录
 */
public record ModelDriftRecord(
        String stdSymbol,
        LocalDateTime ts,
        String modelName,
        BigDecimal driftScore,
        BigDecimal rsiShift,
        BigDecimal macdShift,
        BigDecimal volShift,
        String status) {
}
