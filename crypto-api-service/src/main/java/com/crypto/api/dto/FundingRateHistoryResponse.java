package com.crypto.api.dto;

import java.util.List;

/** 资金费率历史查询结果；latest 与 history 使用同一数据口径。 */
public record FundingRateHistoryResponse(
        String symbol,
        FundingRateSnapshot latest,
        List<FundingRateSnapshot> history,
        int count,
        String provenance) {
}
