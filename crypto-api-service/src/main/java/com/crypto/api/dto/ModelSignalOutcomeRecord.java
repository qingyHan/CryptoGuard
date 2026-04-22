package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型信号后验评估记录
 */
public record ModelSignalOutcomeRecord(
        String stdSymbol,
        LocalDateTime signalTs,
        String modelName,
        String signal,
        BigDecimal score,
        Integer horizonMinutes,
        LocalDateTime evaluatedAt,
        BigDecimal entryPrice,
        BigDecimal exitPrice,
        BigDecimal returnBps,
        BigDecimal alignedReturnBps,
        String outcome) {
}
