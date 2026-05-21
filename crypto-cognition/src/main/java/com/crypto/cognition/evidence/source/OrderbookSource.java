package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.Map;

/**
 * 盘口深度快照数据源的 SPI 接口。
 * <p>
 * 用于在预警发生时抓取最临近时刻的盘口委托单簿（bids/asks）深度分布。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public interface OrderbookSource {

    /**
     * 获取最邻近指定事件触发时刻的盘口深度快照。
     *
     * @param trigger 触发事件
     * @return 包含买卖单深度列表的 Map 结构，若无数据则返回空 Map
     */
    Map<String, Object> latestNear(MarketEvent trigger);
}
