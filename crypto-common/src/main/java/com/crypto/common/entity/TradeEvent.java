package com.crypto.common.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.crypto.common.lineage.SourcePosition;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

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
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class TradeEvent implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String SCHEMA_ID = "trade-event";
    private static final long MIN_SUPPORTED_EPOCH_MS = 946684800000L;
    private static final long MAX_SUPPORTED_EPOCH_MS = 32503680000000L;

    /** 消费端 Kafka 元数据不属于对外发布的成交合同。 */
    @JsonIgnore
    private SourcePosition sourcePosition;

    /** 唯一成交契约标识；实时 Kafka、DWD 与湖仓归档使用同一个值。 */
    @JsonProperty("sv")
    private String schemaVersion;

    /** 跨实时链与归档链稳定的事件标识。 */
    @JsonProperty("id")
    private String eventId;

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

    /** 交易所原始成交 ID；保留非数字 ID，避免为适配 long 而产生内容键碰撞。 */
    @JsonProperty("tid")
    private String sourceTradeId;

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
     * <li>正值：本机晚于交易所（常规链路延迟）</li>
     * <li>负值：交易所时钟领先本机（NTP 漂移、时区错配等），需告警</li>
     * </ul>
     * 引入该字段避免 latencyMs=max(0,..) 把领先时钟夹为 0 反向掩盖问题。
     */
    @JsonProperty("cs")
    private Long clockSkewMs;

    /**
     * 数据质量评分(0-1)
     */
    @JsonProperty("dq")
    private BigDecimal dqScore;

    /** 采集侧摄取时间（UTC epoch millis）。 */
    @JsonProperty("I")
    private Long ingestTime;

    /** 以主动成交方向表达：BUY / SELL。 */
    @JsonProperty("side")
    private String side;

    /** 成交额（price × quantity）。 */
    @JsonProperty("qq")
    private BigDecimal quoteQuantity;

    /** 原始证据引用；默认与稳定 eventId 绑定。 */
    @JsonProperty("rr")
    private String rawRef;

    public SourcePosition getSourcePosition() {
        return sourcePosition == null ? null : sourcePosition.copy();
    }

    public void setSourcePosition(SourcePosition position) {
        this.sourcePosition = position == null ? null : position.copy();
    }

    public static class TradeEventBuilder {
        public TradeEventBuilder sourcePosition(SourcePosition position) {
            this.sourcePosition = position == null ? null : position.copy();
            return this;
        }
    }

    /**
     * 补齐唯一 TradeEvent 契约的派生元数据。该方法就地更新当前对象，避免实时链与归档链
     * 维护两个事件类型或发生字段映射漂移。
     */
    public void ensureCanonicalMetadata() {
        schemaVersion = SCHEMA_ID;
        eventId = stableEventId(this);
        if (ingestTime == null || ingestTime <= 0L) {
            Long baseTime = tradeTime != null ? tradeTime : eventTime;
            long nonNegativeLatency = latencyMs == null ? 0L : Math.max(0L, latencyMs);
            ingestTime = baseTime == null || baseTime <= 0L
                    ? System.currentTimeMillis()
                    : baseTime + nonNegativeLatency;
        }
        if (isBuyerMaker != null) {
            side = Boolean.TRUE.equals(isBuyerMaker) ? "SELL" : "BUY";
        }
        if (price != null && quantity != null) {
            quoteQuantity = price.multiply(quantity);
        }
        if (rawRef == null || rawRef.isBlank() || rawRef.startsWith("event:")) {
            rawRef = "event:" + eventId;
        }
    }

    /** 保留已发布身份；旧事件缺少身份时，所有消费方使用同一内容契约补齐。 */
    public String resolvedEventId() {
        return eventId == null || eventId.isBlank() ? stableEventId(this) : eventId;
    }

    /**
     * 生成稳定事件 ID：来源标识与采集侧一致使用小写，原始交易对保留交易所语义。
     * 优先使用原生成交编号；缺失时使用含订单号、不受 decimal scale 影响的内容键。
     */
    public static String stableEventId(TradeEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("trade event is required");
        }
        String exchange = safe(event.getSourceExchange()).toLowerCase(Locale.ROOT);
        String originalSymbol = safe(event.getSourceSymbol());
        String identity;
        if (event.getTradeId() != null) {
            identity = String.join("|", "source-id", exchange, originalSymbol,
                    event.getTradeId().toString());
        } else if (event.getSourceTradeId() != null && !event.getSourceTradeId().isBlank()) {
            identity = String.join("|", "source-id", exchange, originalSymbol,
                    event.getSourceTradeId().trim());
        } else {
            Long sourceTimestamp = event.getTradeTime() != null ? event.getTradeTime() : event.getEventTime();
            identity = String.join("|",
                    "content-fallback",
                    exchange,
                    originalSymbol,
                    safe(event.getSymbol()).toUpperCase(Locale.ROOT),
                    sourceTimestamp == null ? "" : sourceTimestamp.toString(),
                    canonicalDecimal(event.getPrice()),
                    canonicalDecimal(event.getQuantity()),
                    optionalLong(event.getBuyerOrderId()),
                    optionalLong(event.getSellerOrderId()),
                    Boolean.toString(Boolean.TRUE.equals(event.getIsBuyerMaker())));
        }
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String canonicalDecimal(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    private static String optionalLong(Long value) {
        return value == null ? "" : value.toString();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 计算成交金额（价格 × 数量）。
     * <p>
     * 调用方应当先用 {@link #isValid()} 过滤无效事件；保留 null-safe 兜底是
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

    /** 严格版：要求 price/quantity 非空，否则抛 IllegalStateException。 */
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
        return sourceExchange != null && !sourceExchange.isBlank() // 来源交易所不能为空
                && sourceSymbol != null && !sourceSymbol.isBlank() // 来源交易对不能为空
                && symbol != null && !symbol.isBlank() // 标准交易对不能为空
                && price != null && price.compareTo(BigDecimal.ZERO) > 0 // 价格必须大于0
                && quantity != null && quantity.compareTo(BigDecimal.ZERO) > 0 // 数量必须大于0
                && isSupportedEpochMillis(eventTime) // 事件时间戳必须在可归档范围
                && isSupportedEpochMillis(tradeTime) // 交易时间戳必须在可归档范围
                && (latencyMs == null || latencyMs >= 0) // 延迟不能为负
                && (dqScore == null || (dqScore.compareTo(BigDecimal.ZERO) >= 0
                && dqScore.compareTo(BigDecimal.ONE) <= 0)); // 评分必须在 [0,1]
    }

    /** 实时成交和归档共用的毫秒时间戳范围。 */
    public static boolean isSupportedEpochMillis(Long value) {
        return value != null && value >= MIN_SUPPORTED_EPOCH_MS && value < MAX_SUPPORTED_EPOCH_MS;
    }
}
