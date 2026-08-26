package com.crypto.common.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.List;

/**
 * 盘口深度快照事件（top-N 部分簿）。
 * <p>
 * 来自交易所"部分深度"推流（如 Binance {@code <symbol>@depth20@100ms}）：
 * 每条消息即一份 top-N 已排序快照，<b>无需增量重建本地簿</b>。
 * </p>
 *
 * <h3>数据流向</h3>
 * <pre>
 * 交易所 WS → DepthEvent → (a) Redis 最新快照 market:depth:&lt;exchange&gt;:&lt;symbol&gt;
 *                        → (b) Kafka crypto-depth（由 DepthLiquidityJob 聚合并持久化）
 * </pre>
 *
 * <p>bids 按价格<b>降序</b>（bids[0] = 买一，最高买价）；asks 按价格<b>升序</b>
 * （asks[0] = 卖一，最低卖价）。这是交易所推流的天然顺序，下游可直接取 [0] 算价差。</p>
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DepthEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 归一化交易对（BASE-QUOTE，如 BTC-USDT） */
    private String symbol;

    /** 交易所原始 symbol（如 BTCUSDT） */
    private String sourceSymbol;

    /** 来源交易所（小写，如 binance） */
    private String exchange;

    /** 交易所事件时间（epoch ms） */
    private Long eventTime;

    /** 采集落地时间（epoch ms），用于算端到端滞后 */
    private Long ingestTime;

    /**
     * 交易所最后更新 ID（Binance lastUpdateId）；用于下游判断快照新旧/去重。
     * 部分簿推流自带此字段；缺失时为 null。
     */
    private Long lastUpdateId;

    /** 买盘档位，价格降序（bids[0] = 买一） */
    private List<OrderBookLevel> bids;

    /** 卖盘档位，价格升序（asks[0] = 卖一） */
    private List<OrderBookLevel> asks;

    /** 最优买价（买一），无买盘时 null */
    @JsonIgnore
    public BigDecimal bestBid() {
        return firstValidPrice(bids);
    }

    /** 最优卖价（卖一），无卖盘时 null */
    @JsonIgnore
    public BigDecimal bestAsk() {
        return firstValidPrice(asks);
    }

    /** 中间价 = (买一 + 卖一) / 2，任一缺失返回 null */
    @JsonIgnore
    public BigDecimal midPrice() {
        BigDecimal bid = bestBid();
        BigDecimal ask = bestAsk();
        if (bid == null || ask == null) {
            return null;
        }
        // 保留足够小数位：divide(2, RoundingMode) 会继承被除数 scale，整数价会把 100.5 误舍入成 101。
        int scale = Math.max(8, Math.max(bid.scale(), ask.scale()) + 1);
        return bid.add(ask).divide(BigDecimal.valueOf(2), scale, java.math.RoundingMode.HALF_UP);
    }

    /** 基本有效性：有 symbol、交易所、且至少一侧有档位 */
    @JsonIgnore
    public boolean isValid() {
        return symbol != null && !symbol.isBlank()
                && exchange != null && !exchange.isBlank()
                && eventTime != null && eventTime > 0
                && (hasValidLevel(bids) || hasValidLevel(asks));
    }

    private boolean hasValidLevel(List<OrderBookLevel> levels) {
        if (levels == null || levels.isEmpty()) {
            return false;
        }
        return levels.stream().anyMatch(level -> level != null
                && level.getPrice() != null && level.getPrice().signum() > 0
                && level.getQuantity() != null && level.getQuantity().signum() > 0);
    }

    private BigDecimal firstValidPrice(List<OrderBookLevel> levels) {
        if (levels == null) {
            return null;
        }
        return levels.stream()
                .filter(level -> level != null
                        && level.getPrice() != null && level.getPrice().signum() > 0
                        && level.getQuantity() != null && level.getQuantity().signum() > 0)
                .map(OrderBookLevel::getPrice)
                .findFirst()
                .orElse(null);
    }
}
