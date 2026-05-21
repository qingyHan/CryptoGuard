package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.Map;

/**
 * 技术特征快照数据源的 SPI 接口。
 * <p>
 * 用于在事件发生时刻查询当时算得的多时间尺度技术指标快照（如 RSI / MACD / Trend / Volatility 等）。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public interface FeatureSource {

    /**
     * 获取最邻近指定事件触发时刻的技术指标快照。
     *
     * @param trigger 触发事件
     * @return 包含各项技术指标及版本的 Map 结构，若无数据则返回空 Map
     */
    Map<String, Object> snapshotAt(MarketEvent trigger);
}
