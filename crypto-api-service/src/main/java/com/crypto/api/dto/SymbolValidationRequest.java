package com.crypto.api.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 交易对校验请求
 */
@Data
public class SymbolValidationRequest {
    @NotBlank(message = "交易对符号不能为空")
    private String symbol;

    @NotBlank(message = "计价货币不能为空")
    private String quoteCurrency;
}
