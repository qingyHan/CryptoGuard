package com.crypto.api.dto;

import lombok.Data;

import java.util.List;

/**
 * 管理员交易对同步请求
 */
@Data
public class AdminSymbolSyncRequest {

    /**
     * 交易所列表，默认 okx/binance/bybit
     */
    private List<String> exchanges;

    /**
     * 计价货币白名单（空表示不过滤）
     */
    private List<String> quoteCurrencies;

    /**
     * 每个交易所最大同步条数（1~5000）
     */
    private Integer limit;
}

