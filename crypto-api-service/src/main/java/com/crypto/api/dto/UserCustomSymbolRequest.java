package com.crypto.api.dto;

import lombok.Data;

/**
 * 用户自定义交易对请求
 */
@Data
public class UserCustomSymbolRequest {
    private String symbol;
    private String quoteCurrency;
}
