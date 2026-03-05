package com.crypto.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 批量导入交易对请求
 */
@Data
public class SymbolBatchImportRequest {
    @NotEmpty(message = "交易对列表不能为空")
    private List<String> symbols;

    @NotBlank(message = "计价货币不能为空")
    private String quoteCurrency;

    private Boolean isActive;
    private Boolean collectEnabled;
}
