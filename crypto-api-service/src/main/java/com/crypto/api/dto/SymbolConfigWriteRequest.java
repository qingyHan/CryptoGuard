package com.crypto.api.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 交易对配置写入请求
 */
@Data
public class SymbolConfigWriteRequest {
    private String symbol;
    private String baseCurrency;
    private String quoteCurrency;
    private String displayName;
    private Boolean isActive;
    private Boolean collectEnabled;
    private BigDecimal minPrice;
    private BigDecimal maxPrice;
    private Integer pricePrecision;
}
