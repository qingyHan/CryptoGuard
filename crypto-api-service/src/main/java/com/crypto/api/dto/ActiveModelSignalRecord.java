package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 当前生效模型信号记录。
 *
 * <p>该表用于承接 gate 选中的线上有效信号写路径，
 * 避免运营面和下游消费方仍需自行从 baseline/canary 原始信号里再做一次选择。</p>
 */
public record ActiveModelSignalRecord(
        String stdSymbol,
        String timeframe,
        LocalDateTime ts,
        String modelName,
        String signal,
        BigDecimal score,
        String gateStatus,
        String gateAction,
        String recommendationStatus,
        LocalDateTime updatedAt,
        String modelVersion,
        String featureVersion,
        LocalDateTime featureTs,
        String trainingWindow) {

    public ActiveModelSignalRecord(
            String stdSymbol,
            LocalDateTime ts,
            String modelName,
            String signal,
            BigDecimal score,
            String gateStatus,
            String gateAction,
            String recommendationStatus,
            LocalDateTime updatedAt) {
        this(stdSymbol, "1m", ts, modelName, signal, score, gateStatus, gateAction, recommendationStatus, updatedAt,
                modelName == null ? "unknown-model.v1" : modelName + ".v1",
                "technical-1m-v1", ts, "unknown-training-window");
    }

    public ActiveModelSignalRecord(
            String stdSymbol,
            LocalDateTime ts,
            String modelName,
            String signal,
            BigDecimal score,
            String gateStatus,
            String gateAction,
            String recommendationStatus,
            LocalDateTime updatedAt,
            String modelVersion,
            String featureVersion,
            LocalDateTime featureTs,
            String trainingWindow) {
        this(stdSymbol, "1m", ts, modelName, signal, score, gateStatus, gateAction, recommendationStatus, updatedAt,
                modelVersion, featureVersion, featureTs, trainingWindow);
    }
}
