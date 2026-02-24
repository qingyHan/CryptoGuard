package com.crypto.api.dto;

import lombok.Data;

/**
 * 交易对校验请求
 */
@Data
public class SymbolValidationRequest {
    private String symbol;
    private String quoteCurrency;
}
