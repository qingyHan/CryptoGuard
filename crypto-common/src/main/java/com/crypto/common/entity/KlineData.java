package com.crypto.common.entity;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * K线数据实体类 - OHLCV数据结构
 * 
 * K线（Candlestick）是金融市场的标准数据格式，本类代表一个时间周期内的价格聚合数据。
 * 
 * 数据来源：
 * - 主要来源：Flink作业从TradeEvent流聚合生成（KlineAggregationJob）
 * - 备用来源：OKX REST API（前端直连获取历史数据）
 * 
 * 数据存储：
 * - ClickHouse：持久化存储，用于历史查询和数据分析
 * - Redis：缓存最新K线，用于实时展示
 * 
 * OHLCV字段说明：
 * - Open（开盘价）：时间窗口内的第一笔成交价格
 * - High（最高价）：时间窗口内的最高成交价格
 * - Low（最低价）：时间窗口内的最低成交价格
 * - Close（收盘价）：时间窗口内的最后一笔成交价格
 * - Volume（成交量）：时间窗口内成交的币数量总和
 * - QuoteVolume（成交额）：时间窗口内成交的金额总和
 * - Trades（成交笔数）：时间窗口内的成交次数
 * 
 * 时间周期（interval）：
 * - 1m：1分钟K线（Flink作业生成）
 * - 5m、15m、1h、1d：可通过Flink作业扩展或从OKX API获取
 * 
 * 核心计算方法：
 * - calculateChangePercent()：计算涨跌幅 = (close-open)/open*100
 * - calculateAmplitude()：计算振幅 = (high-low)/open*100
 * - isBullish()：判断是否为阳线（收盘价 > 开盘价）
 * - isValid()：验证K线数据完整性
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KlineData implements Serializable {

    private static final long serialVersionUID = 1L;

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
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime openTime;

    /**
     * 收盘时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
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
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime insertTime;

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
                .multiply(new BigDecimal("100"));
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
                .multiply(new BigDecimal("100"));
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
        return symbol != null && !symbol.isEmpty()
                && interval != null && !interval.isEmpty()
                && openTime != null && closeTime != null
                && open != null && high != null && low != null && close != null
                && volume != null && trades != null;
    }
}
