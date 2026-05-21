package com.crypto.cognition.evidence.source;

import com.crypto.common.entity.TradeEvent;
import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.List;

/**
 * 实时成交/成交脉冲数据源的 SPI 接口。
 * <p>
 * 用于在事件发生时刻抓取交易对附近的一组高频成交事件，用以归因市场微观买卖脉冲。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public interface TradeSource {

    /**
     * 获取指定事件触发时间前后邻近的成交脉冲列表。
     *
     * @param trigger          触发事件
     * @param thresholdVolume  成交量触发阈值（用于微观降噪）
     * @return 密集成交事件列表，若发生异常或无数据则返回空列表
     */
    List<TradeEvent> burstNear(MarketEvent trigger, long thresholdVolume);
}
