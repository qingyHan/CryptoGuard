package com.crypto.api.dto;

import java.time.LocalDateTime;
import java.util.List;

/** 一次推断及线上选择共用的事实，单次写入同一 ClickHouse 分区。 */
public record ModelDecisionRecord(
        String decisionId,
        String contextHash,
        String contextJson,
        LocalDateTime decidedAt,
        String snapshotDigest,
        String inputJson,
        List<ModelSignalRecord> signals,
        String selectedModel,
        String gateStatus,
        String gateAction,
        String recommendationStatus) {

    public ModelDecisionRecord {
        java.util.Objects.requireNonNull(decidedAt, "decidedAt");
        if (decisionId == null || decisionId.isBlank() || contextHash == null || contextHash.isBlank()
                || contextJson == null || contextJson.isBlank() || inputJson == null || inputJson.isBlank()
                || snapshotDigest == null || snapshotDigest.isBlank() || selectedModel == null) {
            throw new IllegalArgumentException("Decision identity and input are required");
        }
        signals = List.copyOf(signals);
        if (signals.isEmpty() || signals.stream().filter(signal -> selectedModel.equals(signal.modelName())).count() != 1) {
            throw new IllegalArgumentException("A decision requires exactly one selected model");
        }
        ModelSignalRecord first = signals.getFirst();
        if (!first.ts().equals(decidedAt.withNano(0))
                || signals.stream().anyMatch(signal -> !first.stdSymbol().equals(signal.stdSymbol())
                || !first.timeframe().equals(signal.timeframe()) || !first.ts().equals(signal.ts())
                || !first.featureTs().equals(signal.featureTs()) || !first.featureVersion().equals(signal.featureVersion()))) {
            throw new IllegalArgumentException("Decision signals must share symbol, timeframe and decision time");
        }
    }

    /** 分钟 K 线不能代表分钟内已发生的决策价格，使用决策后的下一分钟开盘作代理。 */
    public LocalDateTime evaluationTs() {
        return decidedAt.withSecond(0).withNano(0).plusMinutes(1);
    }
}
