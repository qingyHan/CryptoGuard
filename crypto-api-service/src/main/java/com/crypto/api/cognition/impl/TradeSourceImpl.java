package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.TradeSource;
import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;

/**
 * 实时成交/成交脉冲数据源的 SPI 接口实现类。
 * <p>
 * 用于在异常事件发生时刻，提取交易对前后 1 分钟内的微观大单交易脉冲，
 * 过滤低频低额噪点交易，帮助大模型回溯、推演最微观的买卖单博弈特征。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
public class TradeSourceImpl implements TradeSource {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    public TradeSourceImpl(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 获取指定事件触发时间前后邻近的成交脉冲列表。
     *
     * @param trigger          触发事件
     * @param thresholdVolume  成交量触发阈值（数量单位，用于降噪）
     * @return 密集成交事件列表
     */
    @Override
    public List<TradeEvent> burstNear(MarketEvent trigger, long thresholdVolume) {
        if (trigger == null) {
            log.warn("成交脉冲抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyList();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("成交脉冲抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyList();
        }

        // 定义抓取前后各 1 分钟的时间窗口
        LocalDateTime startTime = triggerTime.minusMinutes(1);
        LocalDateTime endTime = triggerTime.plusMinutes(1);

        String startStr = toClickHouseDateTime(startTime);
        String endStr = toClickHouseDateTime(endTime);

        log.debug("开始抓取成交脉冲：交易对={}, 数量阈值={}, 窗口=[{} 至 {}]", symbol, thresholdVolume, startStr, endStr);

        String sql = "SELECT exchange, source_symbol, std_symbol, event_time, trade_id, side, price, qty, quote_qty, latency_ms, dq_score " +
                "FROM dwd_trade_norm " +
                "WHERE std_symbol = ? " +
                "  AND event_time >= toDateTime(?) " +
                "  AND event_time <= toDateTime(?) " +
                "  AND qty >= ? " +
                "ORDER BY event_time DESC LIMIT 1000";

        try {
            List<TradeEvent> trades = clickHouseJdbcTemplate.query(
                    sql,
                    new TradeEventRowMapper(),
                    symbol,
                    startStr,
                    endStr,
                    thresholdVolume
            );
            log.info("成功抓取成交脉冲：交易对={}, 数量={}", symbol, trades.size());
            return trades;
        } catch (Exception e) {
            log.error("从 ClickHouse 抓取成交脉冲发生异常：symbol={}, error={}", symbol, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }

    /**
     * ClickHouse 成交数据映射为标准 TradeEvent 实体。
     */
    private static class TradeEventRowMapper implements RowMapper<TradeEvent> {

        @Override
        public TradeEvent mapRow(ResultSet rs, int rowNum) throws SQLException {
            Timestamp eventTimeTs = rs.getTimestamp("event_time");
            Long eventTimeMillis = eventTimeTs != null ? eventTimeTs.getTime() : null;

            // 侧边主动买卖解析: side='sell' 代表买方是 Maker (被动成交，主动卖单砸盘)
            String side = rs.getString("side");
            Boolean isBuyerMaker = "sell".equalsIgnoreCase(side);

            return TradeEvent.builder()
                    .eventType("TRADE")
                    .eventTime(eventTimeMillis)
                    .symbol(rs.getString("std_symbol"))
                    .sourceExchange(rs.getString("exchange"))
                    .sourceSymbol(rs.getString("source_symbol"))
                    .tradeId(safeParseLong(rs.getString("trade_id")))
                    .price(rs.getBigDecimal("price"))
                    .quantity(rs.getBigDecimal("qty"))
                    .tradeTime(eventTimeMillis)
                    .isBuyerMaker(isBuyerMaker)
                    .latencyMs((long) rs.getInt("latency_ms"))
                    .dqScore(rs.getBigDecimal("dq_score"))
                    .build();
        }

        private Long safeParseLong(String val) {
            if (val == null || val.isBlank()) {
                return 0L;
            }
            try {
                return Long.parseLong(val);
            } catch (NumberFormatException e) {
                // 哈希容错兜底，保证交易 ID 绝对数值转换不崩溃
                return (long) val.hashCode();
            }
        }
    }
}
