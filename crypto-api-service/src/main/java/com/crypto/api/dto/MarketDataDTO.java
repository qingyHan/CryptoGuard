package com.crypto.api.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.crypto.common.market.QuoteAvailability;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 市场数据DTO
 * <p>
 * 用于市场行情数据的传输和展示
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketDataDTO implements Serializable {

    /** 报价生成路径，不代表当前新鲜度或证据质量。 */
    public enum QuoteOrigin { FUSED_SNAPSHOT, SOURCE_SNAPSHOT, HISTORICAL_KLINE, UNKNOWN }

    private static final long serialVersionUID = 1L;

    /**
     * 交易对符号
     */
    private String symbol;

    /**
     * 最新价格
     */
    private BigDecimal price;

    private QuoteOrigin quoteOrigin;
    private QuoteAvailability availability;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Instant validUntil;
    private Long generatedAt;

    public QuoteAvailability getAvailability() {
        return availability == null ? QuoteAvailability.UNAVAILABLE : availability;
    }

    /**
     * 24小时涨跌幅(百分比)
     */
    private BigDecimal change24h;

    /**
     * 24小时最高价
     */
    private BigDecimal high24h;

    /**
     * 24小时最低价
     */
    private BigDecimal low24h;

    /**
     * 24小时成交量
     */
    private BigDecimal volume24h;

    /**
     * 24小时成交额(USDT)
     */
    private BigDecimal quoteVolume24h;

    /**
     * 数据时间
     */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Instant timestamp;

    /**
     * 实时价格数据
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PriceData implements Serializable {
        private QuoteAvailability availability;
        /** 由输入事件确定的报价有效期，不代表缓存续期时间。 */
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Instant validUntil;
        /** 本次快照计算的开始时刻，Unix 毫秒。 */
        private Long generatedAt;

        public QuoteAvailability getAvailability() {
            return availability == null ? QuoteAvailability.UNAVAILABLE : availability;
        }

        public boolean isRealtimeAvailable(Instant now) {
            return (getQuoteOrigin() == QuoteOrigin.FUSED_SNAPSHOT || getQuoteOrigin() == QuoteOrigin.SOURCE_SNAPSHOT)
                    && price != null && price.signum() > 0
                    && updateTime != null && updateTime.isAfter(Instant.EPOCH)
                    && generatedAt != null && generatedAt > 0
                    && getAvailability().currentUntil(validUntil, now)
                    && validUntil.isAfter(updateTime)
                    && validUntil.isAfter(Instant.ofEpochMilli(generatedAt));
        }

        /** 旧缓存缺失来源时保持未知，不能根据请求参数推断实际来源。 */
        private QuoteOrigin quoteOrigin;

        public QuoteOrigin getQuoteOrigin() {
            return quoteOrigin == null ? QuoteOrigin.UNKNOWN : quoteOrigin;
        }
        /**
         * 交易对符号
         */
        private String symbol;

        /**
         * 当前价格
         */
        private BigDecimal price;

        /**
         * 涨跌幅(百分比)
         */
        private BigDecimal changePercent;

        /**
         * 更新时间
         */
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Instant updateTime;
    }

    /**
     * K线数据
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KlineData implements Serializable {
        /**
         * 开盘时间
         */
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Instant openTime;

        /**
         * 开盘价
         */
        private String open;

        /**
         * 最高价
         */
        private String high;

        /**
         * 最低价
         */
        private String low;

        /**
         * 收盘价
         */
        private String close;

        /**
         * 成交量
         */
        private String volume;

        /**
         * 成交额
         */
        private String quoteVolume;

        /**
         * 成交笔数
         */
        private Integer trades;
    }

    /**
     * 交易对信息
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public static class SymbolInfo implements Serializable {
        /**
         * 交易对符号
         */
        private String symbol;

        /**
         * 基础货币
         */
        private String baseAsset;

        /**
         * 计价货币
         */
        private String quoteAsset;

        /**
         * 交易对状态: TRADING, HALT
         */
        private String status;

        /**
         * 是否启用
         */
        private Boolean enabled;

        /**
         * 最新价格
         */
        private BigDecimal lastPrice;

        /**
         * 24小时涨跌幅
         */
        private BigDecimal change24h;

        /**
         * 24小时成交量
         */
        private BigDecimal volume24h;

        /**
         * 24小时最高价
         */
        private BigDecimal high24h;

        /**
         * 24小时最低价
         */
        private BigDecimal low24h;
    }

    /**
     * 市场统计数据
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MarketStatistics implements Serializable {
        /**
         * 交易对总数
         */
        private Integer totalSymbols;

        /**
         * 上涨交易对数量
         */
        private Integer risingCount;

        /**
         * 下跌交易对数量
         */
        private Integer fallingCount;

        /**
         * 平盘交易对数量
         */
        private Integer flatCount;

        /**
         * 24h 总成交额；计价币不统一或采样不完整时为 null。
         */
        private BigDecimal totalVolume24h;

        /** 总成交额的计价币种，不进行隐式外汇换算。 */
        private String volumeQuoteCurrency;

        /**
         * 平均涨跌幅
         */
        private BigDecimal avgChangePercent;

        /**
         * 最大涨幅交易对
         */
        private SymbolInfo topGainer;

        /**
         * 最大跌幅交易对
         */
        private SymbolInfo topLoser;

        /**
         * 统计时间
         */
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Instant statisticsTime;
    }

    /**
     * K线查询请求
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KlineQueryRequest implements Serializable {
        /** 行情读取端口的统一单次条数上限。 */
        public static final int MAX_LIMIT = 1000;

        /**
         * 交易对符号
         */
        private String symbol;

        /**
         * K线周期: 1m, 5m, 15m, 30m, 1h, 4h, 1d
         */
        private String interval;

        /**
         * 开始时间
         */
        private LocalDateTime startTime;

        /**
         * 结束时间
         */
        private LocalDateTime endTime;

        /**
         * 限制数量
         */
        private Integer limit;
    }

    /**
     * K线响应
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KlineResponse implements Serializable {
        /**
         * 交易对符号
         */
        private String symbol;

        /**
         * K线周期
         */
        private String interval;

        /**
         * K线数据列表
         */
        private List<KlineData> data;

        /**
         * 数据总数
         */
        private Integer count;
    }
}
