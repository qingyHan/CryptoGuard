package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型信号记录
 */
public record ModelSignalRecord(
        String stdSymbol,
        String timeframe,
        LocalDateTime ts,
        String modelName,
        String signal,
        BigDecimal score,
        String modelVersion,
        String featureVersion,
        LocalDateTime featureTs,
        String trainingWindow) {

    public ModelSignalRecord(
            String stdSymbol,
            LocalDateTime ts,
            String modelName,
            String signal,
            BigDecimal score) {
        this(stdSymbol, "1m", ts, modelName, signal, score, modelName == null ? "unknown-model.v1" : modelName + ".v1",
                "technical-1m-v1", ts, "unknown-training-window");
    }

    public ModelSignalRecord(
            String stdSymbol,
            LocalDateTime ts,
            String modelName,
            String signal,
            BigDecimal score,
            String modelVersion,
            String featureVersion,
            LocalDateTime featureTs,
            String trainingWindow) {
        this(stdSymbol, "1m", ts, modelName, signal, score, modelVersion, featureVersion, featureTs, trainingWindow);
    }
}
