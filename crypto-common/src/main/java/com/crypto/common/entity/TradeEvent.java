package com.crypto.common.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 实时交易事件实体类 - 系统核心数据模型
 * 
 * 本类代表从交易所WebSocket接收到的单笔成交数据，是系统数据流的基础单元。
 * 
 * 数据来源：
 * - OKX交易所的WebSocket交易频道（trades channel）
 * - Binance WebSocket
 * 
 * 数据流向：交易所WebSocket → TradeEvent对象 → Kafka (crypto-trades主题) → Flink作业处理
 * 
 * 字段说明：
 * - symbol：交易对符号，如"BTCUSDT"、"ETHUSDT"
 * - price：成交价格，使用BigDecimal确保精度
 * - quantity：成交数量（币的数量），如0.5 BTC
 * - tradeTime/eventTime：成交时间戳（毫秒），用于Flink的事件时间处理
 * - isBuyerMaker：买方是否为挂单方（true=主动卖出，false=主动买入）
 * 
 * 核心方法：
 * - calculateAmount()：计算成交金额 = price * quantity
 * - isValid()：验证数据有效性，确保关键字段不为空且大于0
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TradeEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 事件类型
     */
    @JsonProperty("e")
    private String eventType;

    /**
     * 事件时间(毫秒时间戳)
     */
    @JsonProperty("E")
    private Long eventTime;

    /**
     * 交易对符号
     */
    @JsonProperty("s")
    private String symbol;

    /**
     * 交易ID
     */
    @JsonProperty("t")
    private Long tradeId;

    /**
     * 成交价格
     */
    @JsonProperty("p")
    private BigDecimal price;

    /**
     * 成交数量
     */
    @JsonProperty("q")
    private BigDecimal quantity;

    /**
     * 买方订单ID
     */
    @JsonProperty("b")
    private Long buyerOrderId;

    /**
     * 卖方订单ID
     */
    @JsonProperty("a")
    private Long sellerOrderId;

    /**
     * 成交时间
     */
    @JsonProperty("T")
    private Long tradeTime;

    /**
     * 买方是否为挂单方
     */
    @JsonProperty("m")
    private Boolean isBuyerMaker;

    /**
     * 计算成交金额
     * 
     * @return 成交金额(价格 * 数量)
     */
    public BigDecimal calculateAmount() {
        if (price == null || quantity == null) {
            return BigDecimal.ZERO;// 防止空指针异常
        }
        return price.multiply(quantity);
    }

    /**
     * 验证数据有效性
     * 
     * @return true-有效, false-无效
     */
    public boolean isValid() {
        return symbol != null && !symbol.isEmpty() // 交易对不能为空
                && price != null && price.compareTo(BigDecimal.ZERO) > 0 // 价格必须大于0
                && quantity != null && quantity.compareTo(BigDecimal.ZERO) > 0 // 数量必须大于0
                && eventTime != null && eventTime > 0; // 时间戳必须有效
    }
}
