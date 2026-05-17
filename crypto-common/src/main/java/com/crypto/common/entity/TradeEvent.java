package com.crypto.common.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 实时交易事件实体类
 * <p>
 * 系统的原子数据单元，代表交易所撮合引擎产生的一笔真实成交记录。
 * </p>
 * 
 * <h3>数据流向：</h3>
 * <p>
 * 交易所 WebSocket &rarr; {@code TradeEvent} &rarr; Kafka (crypto-trades) &rarr; Flink 聚合/风控
 * </p>
 *
 * @author Qingyang Han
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
     * 来源交易所
     */
    @JsonProperty("x")
    private String sourceExchange;

    /**
     * 交易所原始symbol
     */
    @JsonProperty("ss")
    private String sourceSymbol;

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
     * 数据链路延迟(毫秒)，>=0；交易所时钟领先本机时（now < tradeTime）此字段为 0
     * 并由 {@link #clockSkewMs} 记录负向漂移。
     */
    @JsonProperty("L")
    private Long latencyMs;

    /**
     * 交易所时钟与本机时钟的有符号漂移（毫秒）：
     * <ul>
     *   <li>正值：本机晚于交易所（常规链路延迟）</li>
     *   <li>负值：交易所时钟领先本机（NTP 漂移、时区错配等），需告警</li>
     * </ul>
     * [H-C5] 引入该字段避免 latencyMs=max(0,..) 把领先时钟夹为 0 反向掩盖问题。
     */
    @JsonProperty("cs")
    private Long clockSkewMs;

    /**
     * 数据质量评分(0-1)
     */
    @JsonProperty("dq")
    private BigDecimal dqScore;

    /**
     * 计算成交金额（价格 × 数量）。
     * <p>
     * [L-X2] 调用方应当先用 {@link #isValid()} 过滤无效事件；保留 null-safe 兜底是
     * 为了不让历史调用突然抛 NPE，但返回 {@code BigDecimal.ZERO} 极易让"金额为 0
     * 的真实事件"与"price/quantity 缺失"在下游聚合中无法区分。
     * 推荐改用 {@link #calculateAmountStrict()}。
     * </p>
     */
    public BigDecimal calculateAmount() {
        if (price == null || quantity == null) {
            return BigDecimal.ZERO;// 历史兼容：返回 0 而非抛 NPE
        }
        return price.multiply(quantity);
    }

    /** [L-X2] 严格版：要求 price/quantity 非空，否则抛 IllegalStateException。 */
    public BigDecimal calculateAmountStrict() {
        java.util.Objects.requireNonNull(price, "TradeEvent.price is null");
        java.util.Objects.requireNonNull(quantity, "TradeEvent.quantity is null");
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
                && eventTime != null && eventTime > 0 // 事件时间戳必须有效
                && tradeTime != null && tradeTime > 0; // 交易时间戳必须有效
    }
}
