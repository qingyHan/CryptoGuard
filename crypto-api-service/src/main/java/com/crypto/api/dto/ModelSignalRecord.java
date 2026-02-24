package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型信号记录
 */
public record ModelSignalRecord(
        String stdSymbol,
        LocalDateTime ts,
        String modelName,
        String signal,
        BigDecimal score) {
}
