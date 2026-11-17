package com.crypto.common.enums;

import lombok.Getter;

/**
 * 预警类型枚举
 * <p>
 * 标识系统支持的各类异常模式。
 * </p>
 */
@Getter
public enum AlertType {

    /**
     * 价格突涨
     */
    PRICE_SPIKE("PRICE_SPIKE", "价格突涨"),

    /**
     * 价格暴跌
     */
    PRICE_DROP("PRICE_DROP", "价格暴跌"),

    /**
     * 交易量异常
     */
    VOLUME_ANOMALY("VOLUME_ANOMALY", "交易量异常"),

    /**
     * 巨鲸交易
     */
    WHALE_TRADE("WHALE_TRADE", "巨鲸交易"),

    /**
     * 价格跨交易所套利机会
     */
    ARBITRAGE_OPPORTUNITY("ARBITRAGE_OPPORTUNITY", "套利机会"),

    /**
     * 波动率异常（同比/环比统计型，由 KlineAggregationJob 内置 EnhancedAlertEngine 产出）
     */
    VOLATILITY_ANOMALY("VOLATILITY_ANOMALY", "波动率异常"),

    /**
     * 市场深度失衡
     */
    MARKET_DEPTH_IMBALANCE("MARKET_DEPTH_IMBALANCE", "市场深度失衡"),

    /**
     * 永续合约资金费率异常（极值或符号翻转）
     */
    FUNDING_RATE_ANOMALY("FUNDING_RATE_ANOMALY", "资金费率异常"),

    /**
     * 永续标记价相对指数价的基差异常
     */
    BASIS_ANOMALY("BASIS_ANOMALY", "期现基差异常"),

    // ── 以下类型由 KlineAggregationJob / EnhancedAlertEngine 产生 ──────────────

    /**
     * 波动率激增（实时波动率超过极端阈值，来自 EnhancedAlertEngine）
     */
    VOLATILITY_SURGE("VOLATILITY_SURGE", "波动率激增"),

    /**
     * 趋势反转（均线多空排列切换，来自 EnhancedAlertEngine）
     */
    TREND_REVERSAL("TREND_REVERSAL", "趋势反转"),

    /**
     * 跌破支撑位（来自 EnhancedAlertEngine）
     */
    SUPPORT_BREAK("SUPPORT_BREAK", "跌破支撑"),

    /**
     * 突破压力位（来自 EnhancedAlertEngine）
     */
    RESISTANCE_BREAK("RESISTANCE_BREAK", "突破压力"),

    /**
     * RSI 超买（RSI &gt; 70，来自 EnhancedAlertEngine）
     */
    RSI_OVERBOUGHT("RSI_OVERBOUGHT", "RSI超买"),

    /**
     * RSI 超卖（RSI &lt; 30，来自 EnhancedAlertEngine）
     */
    RSI_OVERSOLD("RSI_OVERSOLD", "RSI超卖"),

    /**
     * 动量变化（价格动量绝对值超阈值，来自 EnhancedAlertEngine）
     */
    MOMENTUM_SHIFT("MOMENTUM_SHIFT", "动量变化"),

    /** 有版本的 CEP 规则命中，实际指标逐项保存在元数据中。 */
    CEP_RULE_MATCH("CEP_RULE_MATCH", "规则命中");

    private final String code;
    private final String description;

    AlertType(String code, String description) {
        this.code = code;
        this.description = description;
    }

    /**
     * 根据code获取枚举
     */
    public static AlertType fromCode(String code) {
        for (AlertType type : values()) {
            if (type.getCode().equals(code)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown AlertType code: " + code);
    }
}
