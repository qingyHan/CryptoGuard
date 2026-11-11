package com.crypto.api.repository;

import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

@Slf4j
class ClickHouseMetadataRepository {

    private final JdbcTemplate clickHouseJdbcTemplate;

    ClickHouseMetadataRepository(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    List<String> querySymbolList() {
        String sql = "SELECT DISTINCT symbol FROM kline_data ORDER BY symbol LIMIT 500";

        try {
            return clickHouseJdbcTemplate.queryForList(sql, String.class);
        } catch (Exception e) {
            log.error("从ClickHouse查询交易对列表失败：err={}", failureReason(e));
            return List.of();
        }
    }

    /** 物理行数，包含等待合并的版本，用于存储元数据。 */
    Long countKlineData() {
        String sql = "SELECT COUNT(*) FROM kline_data";

        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class);
            return count != null ? count : 0L;
        } catch (Exception e) {
            log.error("从ClickHouse统计K线数据总数失败：err={}", failureReason(e));
            return 0L;
        }
    }

    /** 单交易对的物理行数，口径与总数一致。 */
    Long countKlineBySymbol(String symbol) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        String sql = "SELECT COUNT(*) FROM kline_data WHERE symbol = ?";

        try {
            Long count = clickHouseJdbcTemplate.queryForObject(sql, Long.class, dbSymbol);
            return count != null ? count : 0L;
        } catch (Exception e) {
            log.error("从ClickHouse统计交易对K线数据数量失败：err={}", failureReason(e));
            return 0L;
        }
    }

    private static String failureReason(Throwable cause) {
        return cause == null ? "UnknownCause" : cause.getClass().getSimpleName();
    }
}
