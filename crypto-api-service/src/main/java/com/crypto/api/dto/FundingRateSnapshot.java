package com.crypto.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 单个 UTC 小时桶的永续资金费率与标记价/指数价基差事实。 */
public record FundingRateSnapshot(
        String exchange,
        String stdSymbol,
        String exchangeSymbol,
        LocalDateTime bucketTime,
        LocalDateTime observedAt,
        int fundingIntervalHours,
        BigDecimal fundingRate,
        BigDecimal annualizedRate,
        BigDecimal markPrice,
        BigDecimal indexPrice,
        BigDecimal basis,
        BigDecimal basisRate,
        LocalDateTime nextFundingTime,
        String source,
        LocalDateTime processedAt) {
}
