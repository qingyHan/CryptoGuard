package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.FeatureSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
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

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    public FeatureSourceImpl(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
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

        String timeStr = toClickHouseDateTime(triggerTime);
        log.debug("开始抓取特征快照：交易对={}, 截止时间={}", symbol, timeStr);

        String sql = "SELECT rsi, macd, vol, macd_ratio, realized_volatility_20, trend, " +
                "feature_version, ts, timeframe, closed_at, available_at, feature_spec_digest " +
                "FROM ads_feature_snapshot_1m " +
                "WHERE std_symbol = ? " +
                "  AND ts <= toDateTime(?) " +
                "ORDER BY ts DESC LIMIT 1";

        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.query(
                    sql,
                    (rs, rowNum) -> {
                        Map<String, Object> map = new HashMap<>();
                        map.put("rsi", rs.getBigDecimal("rsi"));
                        map.put("macd", rs.getBigDecimal("macd"));
                        map.put("vol", rs.getBigDecimal("vol"));
                        map.put("macd_ratio", rs.getBigDecimal("macd_ratio"));
                        map.put("realized_volatility_20", rs.getBigDecimal("realized_volatility_20"));
                        map.put("trend", rs.getString("trend"));
                        map.put("feature_version", rs.getString("feature_version"));
                        map.put("ts", rs.getTimestamp("ts") != null ? rs.getTimestamp("ts").toLocalDateTime() : null);
                        map.put("timeframe", rs.getString("timeframe"));
                        map.put("closed_at", rs.getTimestamp("closed_at") != null
                                ? rs.getTimestamp("closed_at").toLocalDateTime() : null);
                        map.put("available_at", rs.getTimestamp("available_at") != null
                                ? rs.getTimestamp("available_at").toLocalDateTime() : null);
                        map.put("feature_spec_digest", rs.getString("feature_spec_digest"));
                        return map;
                    },
                    symbol,
                    timeStr
            );

            if (rows.isEmpty()) {
                log.info("未抓取到特征快照：交易对={}, 截止时间={}", symbol, timeStr);
                return Collections.emptyMap();
            }

            Map<String, Object> result = rows.get(0);
            log.info("成功抓取特征快照：交易对={}, ts={}, rsi={}", symbol, result.get("ts"), result.get("rsi"));
            return result;
        } catch (Exception e) {
            log.error("从 ClickHouse 抓取特征快照发生异常：symbol={}, error={}", symbol, e.getMessage(), e);
            return Collections.emptyMap();
        }
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
