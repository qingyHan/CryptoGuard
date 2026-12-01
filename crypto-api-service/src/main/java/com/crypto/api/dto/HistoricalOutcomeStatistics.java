package com.crypto.api.dto;

/** 同一方向和明确后验期限的历史统计；收益为方向对齐后的比例。 */
public record HistoricalOutcomeStatistics(
        int horizonMinutes,
        long sampleCount,
        double winRate,
        double averageAlignedReturn) {
}
