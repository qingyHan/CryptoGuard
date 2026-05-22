package com.crypto.api.cognition.impl;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/**
 * K线数据源的 SPI 接口实现类。
 * <p>
 * 用于在事件分析时，从 ClickHouse 提取指定交易对在触发时刻前后的 1m 级高精 K 线蜡烛图明细。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
public class KlineSourceImpl implements KlineSource {

    private final ClickHouseRepository clickHouseRepository;

    public KlineSourceImpl(ClickHouseRepository clickHouseRepository) {
        this.clickHouseRepository = clickHouseRepository;
    }

    /**
     * 获取指定事件触发时间前后的 K 线数据列表。
     *
     * @param trigger       触发事件
     * @param beforeMinutes 触发前偏移时长（分钟）
     * @param afterMinutes  触发后偏移时长（分钟）
     * @return K 线数据列表
     */
    @Override
    public List<KlineData> windowAround(MarketEvent trigger, int beforeMinutes, int afterMinutes) {
        if (trigger == null) {
            log.warn("K线数据源抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyList();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("K线数据源抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyList();
        }

        // 计算时间窗口边界
        LocalDateTime startTime = triggerTime.minusMinutes(beforeMinutes);
        LocalDateTime endTime = triggerTime.plusMinutes(afterMinutes);

        log.debug("开始抓取K线数据：交易对={}, 窗口=[{} 至 {}]", symbol, startTime, endTime);

        try {
            // 调用 ClickHouseRepository 查询 Canonical K线数据（默认使用1分钟周期，不限条数限制）
            List<KlineData> klines = clickHouseRepository.queryCanonicalKlineData(symbol, "1m", startTime, endTime, null);
            log.info("成功抓取K线数据：交易对={}, 数量={}", symbol, klines != null ? klines.size() : 0);
            return klines != null ? klines : Collections.emptyList();
        } catch (Exception e) {
            log.error("从 ClickHouse 抓取K线数据发生异常：symbol={}, error={}", symbol, e.getMessage(), e);
            return Collections.emptyList();
        }
    }
}
