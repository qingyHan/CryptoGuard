package com.crypto.flink.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 一分钟盘口流动性指标。
 *
 * <p>{@code bidDepthBaseQty} 表示卖单可从 bids 获得的基础币流动性，
 * {@code askDepthBaseQty} 表示买单可从 asks 获得的基础币流动性。两个字段均只统计
 * 中间价上下配置带宽内的 top-N 档位，不代表交易所完整订单簿。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DepthLiquidityMetrics implements Serializable {

    private static final long serialVersionUID = 1L;

    private String exchange;
    private String stdSymbol;
    private long windowStart;
    private long windowEnd;
    private BigDecimal avgRelativeSpread;
    private BigDecimal maxRelativeSpread;
    private BigDecimal avgImbalance;
    private BigDecimal maxAbsImbalance;
    private BigDecimal avgBidDepthBaseQty;
    private BigDecimal avgAskDepthBaseQty;
    private BigDecimal minTotalDepthBaseQty;
    private BigDecimal avgTotalDepthBaseQty;
    private BigDecimal lastTotalDepthBaseQty;
    private BigDecimal depthDropRatio;
    private long sampleCount;
    private long latestEventTime;
    private long latestUpdateId;
    private long maxEventLagMs;
    private BigDecimal latestMidPrice;
    private long processedAt;
}
