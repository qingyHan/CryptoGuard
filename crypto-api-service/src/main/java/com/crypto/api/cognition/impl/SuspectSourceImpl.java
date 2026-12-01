package com.crypto.api.cognition.impl;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.SuspectSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 交叉源可疑偏离事件数据源的 SPI 接口实现类 (第8路源)。
 * <p>
 * 用于在异常事件发生时刻，从 ClickHouse 中提取指定交易对在触发时刻附近（前后1分钟）的共识偏离异常（3-sigma）事件。
 * </p>
 *
 */
@Slf4j
@Service
public class SuspectSourceImpl implements SuspectSource {

    private final ClickHouseRepository clickHouseRepository;

    public SuspectSourceImpl(ClickHouseRepository clickHouseRepository) {
        this.clickHouseRepository = clickHouseRepository;
    }

    /**
     * 获取指定事件触发时间前后邻近的价格共识偏离可疑事件列表。
     *
     * @param trigger 触发事件
     * @return 可疑偏离事件列表（以 Map 承载 Payload），仅无数据时返回空列表，存储异常交给调用边界处理
     */
    @Override
    public List<Map<String, Object>> suspectNear(MarketEvent trigger) {
        if (trigger == null) {
            log.warn("价格共识偏离可疑事件抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyList();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("价格共识偏离可疑事件抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyList();
        }

        return clickHouseRepository.querySuspectEventsBetween(symbol, triggerTime.minusMinutes(1),
                triggerTime.plusMinutes(1));
    }
}
