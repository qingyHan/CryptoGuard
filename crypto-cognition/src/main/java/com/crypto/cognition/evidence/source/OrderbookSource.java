package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.Map;

/**
 * 盘口深度快照数据源的 SPI 接口。
 * <p>
 * 用于在预警发生时抓取最临近时刻的盘口委托单簿（bids/asks）深度分布。
 * </p>
 */
public interface OrderbookSource {

    /**
     * 检查最新盘口是否处于事件锚点前的新鲜窗口；并不提供历史快照回放。
     *
     * @param trigger 触发事件
     * @return 成功包含买卖档位与时间/质量元信息；无可用快照时 available=false 和 missingReason。
     *         无效请求可返回空 Map，基础设施故障向调用边界抛出。
     */
    Map<String, Object> latestNear(MarketEvent trigger);
}
