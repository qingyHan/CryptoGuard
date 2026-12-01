package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.support.JdbcTimes;
import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Query repository for on-chain intelligence ADS tables.
 */
@Slf4j
@Repository
public class OnChainAnalyticsRepository {

    private static final DateTimeFormatter CLICKHOUSE_DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate clickHouseJdbcTemplate;

    public OnChainAnalyticsRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    public enum TransferOrder {
        LATEST, LARGEST_USD
    }

    /** 相同转账事实的两种证据窗口；排序由调用场景明确选择。 */
    public List<OnChainTransferEvent> queryTransferEvents(String symbol, LocalDateTime start, LocalDateTime end,
            TransferOrder order, int limit) {
        String ordering = switch (order) {
            case LATEST -> "block_time DESC";
            case LARGEST_USD -> "amount_usd DESC";
        };
        String sql = "SELECT chain, tx_hash, log_index, asset, std_symbol, block_time, ingest_time, "
                + "from_address, to_address, from_label, to_label, direction, amount, amount_usd, confidence, source "
                + "FROM dwd_onchain_transfer_norm FINAL WHERE std_symbol = ? "
                + "AND block_time >= toDateTime64(?, 9, 'UTC') AND block_time <= toDateTime64(?, 9, 'UTC') "
                + "ORDER BY " + ordering + " LIMIT ?";
        return clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> OnChainTransferEvent.builder()
                .chain(rs.getString("chain")).txHash(rs.getString("tx_hash")).logIndex(rs.getInt("log_index"))
                .asset(rs.getString("asset")).stdSymbol(rs.getString("std_symbol"))
                .blockTime(JdbcTimes.utcDateTime(rs, "block_time"))
                .ingestTime(JdbcTimes.utcDateTime(rs, "ingest_time"))
                .fromAddress(rs.getString("from_address")).toAddress(rs.getString("to_address"))
                .fromLabel(rs.getString("from_label")).toLabel(rs.getString("to_label"))
                .direction(rs.getString("direction")).amount(rs.getBigDecimal("amount"))
                .amountUsd(rs.getBigDecimal("amount_usd")).confidence(rs.getBigDecimal("confidence"))
                .source(rs.getString("source")).build(),
                symbol, JdbcTimes.clickHouseDateTime64(start), JdbcTimes.clickHouseDateTime64(end),
                Math.max(1, Math.min(limit, 1000)));
    }

    public Map<String, Object> queryExchangeFlowSummary(String symbol, int recentHours) {
        String safeSymbol = normalizeSymbol(symbol);
        if (safeSymbol.isBlank()) {
            return emptySummary("", recentHours, "INVALID_SYMBOL");
        }
        int safeRecentHours = sanitizeRecentHours(recentHours);
        String sql = "SELECT std_symbol, " +
                "count() AS window_count, " +
                "round(sum(inflow_usd), 2) AS inflow_usd, " +
                "round(sum(outflow_usd), 2) AS outflow_usd, " +
                "round(sum(netflow_usd), 2) AS netflow_usd, " +
                "sum(whale_count) AS whale_count, " +
                "sum(transfer_count) AS transfer_count, " +
                "round(avg(confidence), 4) AS confidence, " +
                "argMax(netflow_signal, window_start) AS latest_signal, " +
                "argMax(top_chain, window_start) AS top_chain, " +
                "max(window_start) AS latest_window " +
                "FROM ads_onchain_exchange_flow_1h FINAL " +
                "WHERE std_symbol = ? AND window_start >= toDateTime(?) " +
                "GROUP BY std_symbol";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, safeSymbol, toClickHouseDateTime(DateTimeUtil.nowUtc().minusHours(safeRecentHours)));
            if (rows == null || rows.isEmpty()) {
                return emptySummary(safeSymbol, safeRecentHours, "NO_DATA");
            }
            Map<String, Object> result = rows.get(0);
            result.put("recentHours", safeRecentHours);
            result.put("status", "READY");
            return result;
        } catch (Exception ex) {
            log.warn("Query on-chain exchange flow summary failed: type={}", ex.getClass().getSimpleName());
            throw new ClickHouseQueryException("queryExchangeFlowSummary", ex);
        }
    }

    public List<Map<String, Object>> queryRecentExchangeFlows(String symbol, int recentHours, int limit) {
        String safeSymbol = normalizeSymbol(symbol);
        if (safeSymbol.isBlank()) {
            return List.of();
        }
        int safeRecentHours = sanitizeRecentHours(recentHours);
        int safeLimit = Math.max(1, Math.min(limit, 200));
        String sql = "SELECT std_symbol, window_start, inflow_usd, outflow_usd, netflow_usd, " +
                "netflow_signal, whale_count, transfer_count, top_chain, confidence, updated_at " +
                "FROM ads_onchain_exchange_flow_1h FINAL " +
                "WHERE std_symbol = ? AND window_start >= toDateTime(?) " +
                "ORDER BY window_start DESC LIMIT ?";
        try {
            return clickHouseJdbcTemplate.queryForList(
                    sql,
                    safeSymbol,
                    toClickHouseDateTime(DateTimeUtil.nowUtc().minusHours(safeRecentHours)),
                    safeLimit);
        } catch (Exception ex) {
            log.warn("Query recent on-chain exchange flows failed: type={}", ex.getClass().getSimpleName());
            throw new ClickHouseQueryException("queryRecentExchangeFlows", ex);
        }
    }

    public Map<String, Object> queryLabelCoverage(String symbol, int recentHours) {
        String safeSymbol = normalizeSymbol(symbol);
        if (safeSymbol.isBlank()) {
            return emptyLabelCoverage("", recentHours, "INVALID_SYMBOL");
        }
        int safeRecentHours = sanitizeRecentHours(recentHours);
        String sql = "SELECT std_symbol, " +
                "transfer_count, labeled_address_refs, labeled_transfer_count, " +
                "round(labeled_address_refs / greatest(transfer_count * 2, 1), 4) AS label_coverage, " +
                "round(labeled_transfer_count / greatest(transfer_count, 1), 4) AS labeled_transfer_ratio, " +
                "round(avg_confidence, 4) AS avg_confidence " +
                "FROM (" +
                "SELECT std_symbol, " +
                "count() AS transfer_count, " +
                "sum(if(notEmpty(from_label), 1, 0) + if(notEmpty(to_label), 1, 0)) AS labeled_address_refs, " +
                "sum(if(notEmpty(from_label) OR notEmpty(to_label), 1, 0)) AS labeled_transfer_count, " +
                "avg(confidence) AS avg_confidence " +
                "FROM dwd_onchain_transfer_norm FINAL " +
                "WHERE std_symbol = ? AND block_time >= toDateTime(?) " +
                "GROUP BY std_symbol)";
        try {
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(
                    sql, safeSymbol, toClickHouseDateTime(DateTimeUtil.nowUtc().minusHours(safeRecentHours)));
            if (rows == null || rows.isEmpty()) {
                return emptyLabelCoverage(safeSymbol, safeRecentHours, "NO_DATA");
            }
            Map<String, Object> result = rows.get(0);
            result.put("recentHours", safeRecentHours);
            result.put("status", "READY");
            return result;
        } catch (Exception ex) {
            log.warn("Query on-chain label coverage failed: type={}", ex.getClass().getSimpleName());
            throw new ClickHouseQueryException("queryLabelCoverage", ex);
        }
    }

    private Map<String, Object> emptySummary(String symbol, int recentHours, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("std_symbol", symbol);
        result.put("recentHours", sanitizeRecentHours(recentHours));
        result.put("status", status);
        result.put("window_count", 0);
        result.put("inflow_usd", 0);
        result.put("outflow_usd", 0);
        result.put("netflow_usd", 0);
        result.put("whale_count", 0);
        result.put("transfer_count", 0);
        result.put("confidence", 0);
        result.put("latest_signal", "NO_DATA");
        result.put("top_chain", "");
        return result;
    }

    private Map<String, Object> emptyLabelCoverage(String symbol, int recentHours, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("std_symbol", symbol);
        result.put("recentHours", sanitizeRecentHours(recentHours));
        result.put("status", status);
        result.put("transfer_count", 0);
        result.put("labeled_address_refs", 0);
        result.put("labeled_transfer_count", 0);
        result.put("label_coverage", 0);
        result.put("labeled_transfer_ratio", 0);
        result.put("avg_confidence", 0);
        return result;
    }

    private String normalizeSymbol(String symbol) {
        String normalized = SymbolUtils.normalizeSymbol(symbol);
        return normalized == null ? "" : normalized.trim();
    }

    private int sanitizeRecentHours(int recentHours) {
        return Math.max(1, Math.min(recentHours <= 0 ? 72 : recentHours, 24 * 30));
    }

    private String toClickHouseDateTime(LocalDateTime value) {
        return value.truncatedTo(ChronoUnit.SECONDS).format(CLICKHOUSE_DATETIME_FORMATTER);
    }
}
