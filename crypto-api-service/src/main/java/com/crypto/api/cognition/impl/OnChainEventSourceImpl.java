package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OnChainEventSource;
import com.crypto.common.entity.OnChainTransferEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;

/**
 * 链上大额异动事件数据源的 SPI 接口实现类。
 * <p>
 * 用于在事件发生时刻，提取指定交易对时间窗口内（前后各 window）的链上充提与大额转移异动。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
public class OnChainEventSourceImpl implements OnChainEventSource {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    public OnChainEventSourceImpl(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 获取指定事件触发时间段内（前后各 window 长度）的链上转账异动事件。
     *
     * @param trigger 触发事件
     * @param window  查询时间范围窗口长度
     * @return 链上大额转账记录列表，若发生异常或无数据则返回空列表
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

        // 计算时间窗口边界
        LocalDateTime startTime = triggerTime.minus(actualWindow);
        LocalDateTime endTime = triggerTime.plus(actualWindow);

        String startStr = toClickHouseDateTime(startTime);
        String endStr = toClickHouseDateTime(endTime);

        log.debug("开始抓取链上转账：交易对={}, 窗口=[{} 至 {}]", symbol, startStr, endStr);

        String sql = "SELECT chain, tx_hash, log_index, asset, std_symbol, block_time, ingest_time, " +
                "from_address, to_address, from_label, to_label, direction, amount, amount_usd, confidence, source " +
                "FROM dwd_onchain_transfer_norm " +
                "WHERE std_symbol = ? " +
                "  AND block_time >= toDateTime(?) " +
                "  AND block_time <= toDateTime(?) " +
                "ORDER BY block_time DESC LIMIT 1000";

        try {
            List<OnChainTransferEvent> events = clickHouseJdbcTemplate.query(
                    sql,
                    new OnChainTransferEventRowMapper(),
                    symbol,
                    startStr,
                    endStr
            );
            log.info("成功抓取链上转账：交易对={}, 数量={}", symbol, events.size());
            return events;
        } catch (Exception e) {
            log.error("从 ClickHouse 抓取链上转账发生异常：symbol={}, error={}", symbol, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }

    /**
     * ClickHouse 链上数据映射为标准 OnChainTransferEvent 实体。
     */
    private static class OnChainTransferEventRowMapper implements RowMapper<OnChainTransferEvent> {

        @Override
        public OnChainTransferEvent mapRow(ResultSet rs, int rowNum) throws SQLException {
            Timestamp blockTimeTs = rs.getTimestamp("block_time");
            LocalDateTime blockTime = blockTimeTs != null ? blockTimeTs.toLocalDateTime() : null;

            Timestamp ingestTimeTs = rs.getTimestamp("ingest_time");
            LocalDateTime ingestTime = ingestTimeTs != null ? ingestTimeTs.toLocalDateTime() : null;

            return OnChainTransferEvent.builder()
                    .chain(rs.getString("chain"))
                    .txHash(rs.getString("tx_hash"))
                    .logIndex(rs.getInt("log_index"))
                    .asset(rs.getString("asset"))
                    .stdSymbol(rs.getString("std_symbol"))
                    .fromAddress(rs.getString("from_address"))
                    .toAddress(rs.getString("to_address"))
                    .fromLabel(rs.getString("from_label"))
                    .toLabel(rs.getString("to_label"))
                    .direction(rs.getString("direction"))
                    .amount(rs.getBigDecimal("amount"))
                    .amountUsd(rs.getBigDecimal("amount_usd"))
                    .confidence(rs.getBigDecimal("confidence"))
                    .source(rs.getString("source"))
                    .blockTime(blockTime)
                    .ingestTime(ingestTime)
                    .build();
        }
    }
}
