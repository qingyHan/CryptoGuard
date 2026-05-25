package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.SuspectSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 交叉源可疑偏离事件数据源的 SPI 接口实现类 (第8路源)。
 * <p>
 * 用于在异常事件发生时刻，从 ClickHouse 中提取指定交易对在触发时刻附近（前后1分钟）的共识偏离异常（3-sigma）事件。
 * </p>
 *
 * @author Antigravity
 * @since 2.1.0
 */
@Slf4j
@Service
public class SuspectSourceImpl implements SuspectSource {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    public SuspectSourceImpl(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 获取指定事件触发时间前后邻近的价格共识偏离可疑事件列表。
     *
     * @param trigger 触发事件
     * @return 可疑偏离事件列表（以 Map 承载 Payload），若异常或无数据则返回空列表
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

        // 定义抓取前后各 1 分钟的时间窗口
        LocalDateTime startTime = triggerTime.minusMinutes(1);
        LocalDateTime endTime = triggerTime.plusMinutes(1);

        String startStr = toClickHouseDateTime(startTime);
        String endStr = toClickHouseDateTime(endTime);

        log.debug("开始抓取价格共识偏离可疑事件：交易对={}, 窗口=[{} 至 {}]", symbol, startStr, endStr);

        String sql = "SELECT event_id, timestamp, symbol, suspect_source, source_median, consensus_median, " +
                "deviation, stddev, deviation_sigma, created_at " +
                "FROM ads_dq_suspect_events " +
                "WHERE symbol = ? " +
                "  AND timestamp >= toDateTime(?) " +
                "  AND timestamp <= toDateTime(?) " +
                "ORDER BY timestamp DESC LIMIT 100";

        try {
            List<Map<String, Object>> results = clickHouseJdbcTemplate.queryForList(
                    sql,
                    symbol,
                    startStr,
                    endStr
            );
            log.info("成功抓取价格共识偏离可疑事件：交易对={}, 数量={}", symbol, results.size());
            return results;
        } catch (Exception e) {
            log.error("从 ClickHouse 抓取价格共识偏离可疑事件发生异常：symbol={}, error={}", symbol, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
