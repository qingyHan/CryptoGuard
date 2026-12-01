package com.crypto.api.cognition.impl;

import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.FeatureSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Map;

/**
 * 技术特征快照数据源的 SPI 接口实现类。
 * <p>
 * 用于在事件发生时刻，从 ClickHouse 查询该时刻最新的技术指标特征快照（如 RSI, MACD, Trend, Vol 等）。
 * </p>
 *
 */
@Slf4j
@Service
public class FeatureSourceImpl implements FeatureSource {

    private final FeatureModelRepository featureModelRepository;

    public FeatureSourceImpl(FeatureModelRepository featureModelRepository) {
        this.featureModelRepository = featureModelRepository;
    }

    /**
     * 获取最邻近指定事件触发时刻的技术指标快照。
     *
     * @param trigger 触发事件
     * @return 包含各项技术指标及版本的 Map 结构，若无数据则返回空 Map
     */
    @Override
    public Map<String, Object> snapshotAt(MarketEvent trigger) {
        if (trigger == null) {
            log.warn("特征快照抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyMap();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("特征快照抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyMap();
        }

        return featureModelRepository.queryFeatureSnapshotAt(symbol, triggerTime);
    }
}
