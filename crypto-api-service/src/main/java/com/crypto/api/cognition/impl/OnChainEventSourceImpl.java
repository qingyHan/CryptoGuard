package com.crypto.api.cognition.impl;

import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OnChainEventSource;
import com.crypto.common.entity.OnChainTransferEvent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 链上大额异动事件数据源的 SPI 接口实现类。
 * <p>
 * 用于在事件发生时刻，提取指定交易对时间窗口内（前后各 window）的链上充提与大额转移异动。
 * </p>
 *
 */
@Slf4j
@Service
public class OnChainEventSourceImpl implements OnChainEventSource {

    private final OnChainAnalyticsRepository onChainAnalyticsRepository;

    public OnChainEventSourceImpl(OnChainAnalyticsRepository onChainAnalyticsRepository) {
        this.onChainAnalyticsRepository = onChainAnalyticsRepository;
    }

    /**
     * 获取指定事件触发时间段内（前后各 window 长度）的链上转账异动事件。
     *
     * @param trigger 触发事件
     * @param window  查询时间范围窗口长度
     * @return 链上大额转账记录列表；仅无数据时为空，存储异常交给调用边界处理
     */
    @Override
    public List<OnChainTransferEvent> eventsNear(MarketEvent trigger, Duration window) {
        if (trigger == null) {
            log.warn("链上转账抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyList();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("链上转账抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyList();
        }

        Duration actualWindow = window != null ? window : Duration.ofMinutes(5);
        return onChainAnalyticsRepository.queryTransferEvents(symbol, triggerTime.minus(actualWindow),
                triggerTime.plus(actualWindow), OnChainAnalyticsRepository.TransferOrder.LATEST, 1000);
    }
}
