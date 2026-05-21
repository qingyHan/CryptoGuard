package com.crypto.cognition.evidence.source;

import com.crypto.common.entity.KlineData;
import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.List;

/**
 * K线数据源的 SPI 接口。
 * <p>
 * 用于并行证据收集器并行抓取触发时刻前后的 K 线蜡烛图快照数据。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public interface KlineSource {

    /**
     * 获取指定事件触发时间前后的 K 线数据列表。
     *
     * @param trigger       触发事件
     * @param beforeMinutes 触发前偏移时长（分钟）
     * @param afterMinutes  触发后偏移时长（分钟）
     * @return K 线数据列表，若发生异常或无数据则返回空列表
     */
    List<KlineData> windowAround(MarketEvent trigger, int beforeMinutes, int afterMinutes);
}
