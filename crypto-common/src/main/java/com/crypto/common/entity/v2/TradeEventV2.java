package com.crypto.common.entity.v2;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 标准化成交事件 v2
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TradeEventV2 implements Serializable {

    private static final long serialVersionUID = 1L;

    private String exchange;
    private String sourceSymbol;
    private String stdSymbol;
    private LocalDateTime eventTime;
    private LocalDateTime ingestTime;
    private String tradeId;
    private String side;
    private BigDecimal price;
    private BigDecimal qty;
    private BigDecimal quoteQty;
    private Long latencyMs;
    private BigDecimal dqScore;
    private String rawRef;
}
