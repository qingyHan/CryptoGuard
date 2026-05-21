package com.crypto.cognition.evidence.source;

import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.cognition.evidence.model.MarketEvent;

import java.time.Duration;
import java.util.List;

/**
 * 链上大额异动事件数据源的 SPI 接口。
 * <p>
 * 用于在事件发生时刻并行拉取智能合约、链上巨鲸充提大额划转记录，用以进行链上因果链推断。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
public interface OnChainEventSource {

    /**
     * 获取指定事件触发时间段内（例如前后各 5 分钟）的链上转账异动事件。
     *
     * @param trigger 触发事件
     * @param window  查询时间范围窗口长度
     * @return 链上大额转账记录列表，若发生异常或无数据则返回空列表
     */
    List<OnChainTransferEvent> eventsNear(MarketEvent trigger, Duration window);
}
