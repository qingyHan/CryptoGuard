package com.crypto.common.constants;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 数据源公共常量
 * <p>
 * 所有模块（collector / flink / api）共享的数据源基础权重和可信度配置。
 * 避免在多个类中重复定义导致不一致。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
public final class SourceConstants {

    private SourceConstants() {
    }

    /**
     * 各数据源的基础可信度权重。
     * <ul>
     *   <li>binance: 1.05（全球最大交易所，流动性最强）</li>
     *   <li>okx: 1.00（基准权重）</li>
     *   <li>bybit: 0.95（相对较小的交易所）</li>
     * </ul>
     * 实际权重 = 基础权重 × DQ Score（数据质量分）
     */
    public static final Map<String, BigDecimal> SOURCE_BASE_WEIGHTS = Map.of(
            "okx",     new BigDecimal("1.00"),
            "binance", new BigDecimal("1.05"),
            "bybit",   new BigDecimal("0.95"));
}
