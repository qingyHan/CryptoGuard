package com.crypto.api.dto;

import lombok.Data;

import java.util.List;

/**
 * 批量导入交易对请求
 */
@Data
public class SymbolBatchImportRequest {
    private List<String> symbols;
    private String quoteCurrency;
    private Boolean isActive;
    private Boolean collectEnabled;
}
