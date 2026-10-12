package com.crypto.common.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 跨交易所套利事件。
 *
 * <p>统一承接独立套利作业输出到 Kafka / WebSocket / 前端工作台的 payload，
 * 避免 API 层继续依赖 Flink Job 内部类名。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ArbitrageAlertEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 业务租户；独立市场作业产生的公共事件保持为空。 */
    private Long tenantId;
    private String symbol;
    private long detectedAt;
    private String highExchange;
    private BigDecimal highPrice;
    private String lowExchange;
    private BigDecimal lowPrice;
    private BigDecimal spread;
    private BigDecimal spreadPct;
    private Long durationMs;
    private Integer exchangeCount;
    private String sourceType;
    private String sourceLabel;
}
