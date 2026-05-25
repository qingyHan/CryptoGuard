package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.List;
import java.util.Map;

/**
 * 交叉源价格异常（可疑偏离）数据源的 SPI 接口 (8th Source)。
 * <p>
 * 用于在异常事件发生时刻，提取交易对附近的多交易所价格共识偏离异常（3-sigma）事件。
 * </p>
 *
 * @author Antigravity
 * @since 2.1.0
 */
public interface SuspectSource {

    /**
     * 获取指定事件触发时间前后邻近的价格共识偏离可疑事件列表。
     *
     * @param trigger 触发事件
     * @return 可疑偏离事件列表（以 Map 承载 Payload），若异常或无数据则返回空列表
     */
    List<Map<String, Object>> suspectNear(MarketEvent trigger);
}
