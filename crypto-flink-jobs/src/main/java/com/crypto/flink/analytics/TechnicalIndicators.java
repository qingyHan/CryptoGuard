package com.crypto.flink.analytics;

/**
 * 技术指标计算器 — Flink 模块委托层
 *
 * 所有指标计算逻辑已统一到 crypto-common 的
 * {@link com.crypto.common.analytics.TechnicalIndicators}。
 * 本类仅作类型别名保留向后兼容（RealTimeAnalyzer 等同包引用不需要改代码）。
 *
 * @author Qingyang Han
 * @since 1.0.0
 * @see com.crypto.common.analytics.TechnicalIndicators
 */
public class TechnicalIndicators extends com.crypto.common.analytics.TechnicalIndicators {
    // 纯继承——所有 static 方法和内部类（MACDResult、BollingerBandsResult、KDJResult、
    // EnhancedBollingerBandsResult）均通过继承可见。
    // RealTimeAnalyzer 中的 TechnicalIndicators.calculateMACD() 等调用无需任何修改。
}
