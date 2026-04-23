package com.crypto.api.dto;

import com.crypto.api.entity.SymbolConfig;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 交易对配置对外视图
 */
@Value
@Builder
public class SymbolConfigView {
    Long id;
    String symbol;
    String baseCurrency;
    String quoteCurrency;
    String displayName;
    Boolean isActive;
    Boolean collectEnabled;
    BigDecimal minPrice;
    BigDecimal maxPrice;
    Integer pricePrecision;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant createdAt;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant updatedAt;

    public static SymbolConfigView from(SymbolConfig symbolConfig) {
        if (symbolConfig == null) {
            return null;
        }
        return SymbolConfigView.builder()
                .id(symbolConfig.getId())
                .symbol(symbolConfig.getSymbol())
                .baseCurrency(symbolConfig.getBaseCurrency())
                .quoteCurrency(symbolConfig.getQuoteCurrency())
                .displayName(symbolConfig.getDisplayName())
                .isActive(symbolConfig.getIsActive())
                .collectEnabled(symbolConfig.getCollectEnabled())
                .minPrice(symbolConfig.getMinPrice())
                .maxPrice(symbolConfig.getMaxPrice())
                .pricePrecision(symbolConfig.getPricePrecision())
                .createdAt(symbolConfig.getCreatedAt() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(symbolConfig.getCreatedAt()))
                .updatedAt(symbolConfig.getUpdatedAt() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(symbolConfig.getUpdatedAt()))
                .build();
    }
}
