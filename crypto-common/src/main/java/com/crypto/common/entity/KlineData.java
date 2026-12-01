package com.crypto.common.entity;

import com.crypto.common.lineage.SourceRevision;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.HashMap;

/**
 * K线数据实体类 (OHLCV)
 * <p>
 * 代表金融市场标准的时间周期聚合数据（Candlestick）。包含开高低收价格、成交量等核心指标。
 * </p>
 * 
 * <h3>数据来源与存储：</h3>
 * <ul>
 *   <li><strong>来源</strong>：由 Flink 作业从实时 {@link TradeEvent} 流聚合生成。</li>
 *   <li><strong>存储</strong>：ClickHouse (历史分析) + Redis (实时缓存)。</li>
 * </ul>
 * 
 * <h3>时间周期：</h3>
 * 支持 1m, 5m, 15m, 1h, 4h, 1d 等标准周期。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class KlineData implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String SCHEMA_ID = "v2.kline-data";
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /** 级联 K 线的逐分钟来源修订，以 UTC 开始时间的毫秒时间戳为键。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSerialize(contentUsing = ToStringSerializer.class)
    @JsonDeserialize(contentUsing = SourceRevision.Deserializer.class)
    private Map<Long, Long> sourceRevisions;

    /**
     * 交易对符号
     */
    private String symbol;

    /**
     * 时间周期: 1m, 5m, 15m, 1h, 1d
     */
    private String interval;

    /**
     * 开盘时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime openTime;

    /**
     * 收盘时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime closeTime;

    /**
     * 开盘价
     */
    private BigDecimal open;

    /**
     * 最高价
     */
    private BigDecimal high;

    /**
     * 最低价
     */
    private BigDecimal low;

    /**
     * 收盘价
     */
    private BigDecimal close;

    /**
     * 成交量(币的数量)
     */
    private BigDecimal volume;

    /**
     * 成交额(USDT金额)
     */
    private BigDecimal quoteVolume;

    /**
     * 成交笔数
     */
    private Integer trades;

    /**
     * 插入时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime insertTime;

    /** 由正式生产端分配，落盘及重放保持不变。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSerialize(using = ToStringSerializer.class)
    @JsonDeserialize(using = SourceRevision.Deserializer.class)
    private Long sourceVersion;

    public Map<Long, Long> getSourceRevisions() {
        return sourceRevisions == null ? null : new HashMap<>(sourceRevisions);
    }

    public void setSourceRevisions(Map<Long, Long> revisions) {
        this.sourceRevisions = revisions == null ? null : new HashMap<>(revisions);
    }

    public static class KlineDataBuilder {
        public KlineDataBuilder sourceRevisions(Map<Long, Long> revisions) {
            this.sourceRevisions = revisions == null ? null : new HashMap<>(revisions);
            return this;
        }
    }

    /**
     * 计算涨跌幅百分比
     * 
     * @return (收盘价 - 开盘价) / 开盘价 × 100%
     */
    public BigDecimal calculateChangePercent() {
        if (open == null || close == null || open.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        return close.subtract(open)
                .divide(open, 6, RoundingMode.HALF_UP)// 保留6位小数，四舍五入
                .multiply(HUNDRED);
    }

    /**
     * 计算振幅百分比
     * 
     * @return (最高价 - 最低价) / 开盘价 × 100%
     */
    public BigDecimal calculateAmplitude() {
        if (open == null || high == null || low == null || open.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        return high.subtract(low)
                .divide(open, 6, RoundingMode.HALF_UP)
                .multiply(HUNDRED);
    }

    /**
     * 判断是否为阳线
     * 
     * @return true-阳线, false-阴线或平
     */
    public boolean isBullish() {
        return close != null && open != null && close.compareTo(open) > 0;
    }

    /**
     * 验证数据完整性
     * 
     * @return true-有效, false-无效
     */
    public boolean isValid() {
        return symbol != null && !symbol.isBlank()
                && interval != null && !interval.isBlank()
                && openTime != null && closeTime != null
                && !closeTime.isBefore(openTime)
                && open != null && high != null && low != null && close != null
                && open.signum() > 0 && high.signum() > 0 && low.signum() > 0 && close.signum() > 0
                && high.compareTo(open) >= 0 && high.compareTo(close) >= 0
                && low.compareTo(open) <= 0 && low.compareTo(close) <= 0
                && high.compareTo(low) >= 0
                && volume != null && volume.signum() >= 0
                && (quoteVolume == null || quoteVolume.signum() >= 0)
                && trades != null && trades >= 0;
    }
}
