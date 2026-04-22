package com.crypto.common.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * DQ 过滤后被隔离的交易事件。
 *
 * <p>用于保留被 DwdEtlJob 拒绝的事件证据链，支持 quarantine 表持久化与 Kafka DLQ 旁路。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DqRejectedTradeEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long eventTime;
    private Long quarantinedAt;
    private String stdSymbol;
    private String sourceExchange;
    private String sourceSymbol;
    private String tradeId;
    private String side;
    private BigDecimal price;
    private BigDecimal quantity;
    private BigDecimal quoteQty;
    private Long latencyMs;
    private BigDecimal dqScore;
    private String reasonCode;
    private String reasonDetail;
    private String stage;
    private String rawEventJson;
}
