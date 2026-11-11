package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型信号后验评估记录
 */
public record ModelSignalOutcomeRecord(
        String stdSymbol,
        String timeframe,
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
        BigDecimal maxAdverseExcursionBps,
        String outcome,
        String modelVersion,
        String featureVersion,
        String decisionId,
        LocalDateTime decidedAt,
        LocalDateTime evaluationTs) {

    public ModelSignalOutcomeRecord(
            String stdSymbol, String timeframe, LocalDateTime signalTs, String modelName,
            String signal, BigDecimal score, Integer horizonMinutes, LocalDateTime evaluatedAt,
            BigDecimal entryPrice, BigDecimal exitPrice, BigDecimal returnBps,
            BigDecimal alignedReturnBps, BigDecimal maxAdverseExcursionBps, String outcome,
            String modelVersion, String featureVersion) {
        this(stdSymbol, timeframe, signalTs, modelName, signal, score, horizonMinutes, evaluatedAt,
                entryPrice, exitPrice, returnBps, alignedReturnBps, maxAdverseExcursionBps, outcome,
                modelVersion, featureVersion, "", signalTs, signalTs);
    }


    public ModelSignalOutcomeRecord(
            String stdSymbol, String timeframe, LocalDateTime signalTs, String modelName,
            String signal, BigDecimal score, Integer horizonMinutes, LocalDateTime evaluatedAt,
            BigDecimal entryPrice, BigDecimal exitPrice, BigDecimal returnBps,
            BigDecimal alignedReturnBps, BigDecimal maxAdverseExcursionBps, String outcome) {
        this(stdSymbol, timeframe, signalTs, modelName, signal, score, horizonMinutes, evaluatedAt,
                entryPrice, exitPrice, returnBps, alignedReturnBps, maxAdverseExcursionBps, outcome, "", "");
    }

    public ModelSignalOutcomeRecord(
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
        this(stdSymbol, "1m", signalTs, modelName, signal, score, horizonMinutes, evaluatedAt,
                entryPrice, exitPrice, returnBps, alignedReturnBps, BigDecimal.ZERO, outcome);
    }

    public ModelSignalOutcomeRecord(
            String stdSymbol,
            String timeframe,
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
        this(stdSymbol, timeframe, signalTs, modelName, signal, score, horizonMinutes, evaluatedAt,
                entryPrice, exitPrice, returnBps, alignedReturnBps, BigDecimal.ZERO, outcome);
    }
}
