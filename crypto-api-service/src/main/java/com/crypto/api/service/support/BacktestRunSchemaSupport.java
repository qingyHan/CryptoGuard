package com.crypto.api.service.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Ensures newer backtest payload columns exist on long-lived local databases.
 */
@Slf4j
@Component
public class BacktestRunSchemaSupport {

    private final JdbcTemplate jdbcTemplate;
    private volatile Boolean resultJsonColumnAvailable;

    public BacktestRunSchemaSupport(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isResultJsonColumnAvailable() {
        Boolean cached = resultJsonColumnAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (resultJsonColumnAvailable != null) {
                return resultJsonColumnAvailable;
            }
            resultJsonColumnAvailable = ensureResultJsonColumn();
            return resultJsonColumnAvailable;
        }
    }

    private boolean ensureResultJsonColumn() {
        try {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.COLUMNS "
                            + "WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 'backtest_runs' "
                            + "AND COLUMN_NAME = 'result_json'",
                    Integer.class);
            if (count != null && count > 0) {
                return true;
            }

            jdbcTemplate.execute("ALTER TABLE backtest_runs "
                    + "ADD COLUMN result_json MEDIUMTEXT NULL COMMENT '完整回测结果(JSON)' AFTER data_snapshot");
            log.info("Added backtest_runs.result_json column for persisted backtest payloads");
            return true;
        } catch (Exception ex) {
            log.warn("Backtest result persistence will stay in summary-only mode because "
                    + "backtest_runs.result_json is unavailable: {}", ex.getMessage());
            return false;
        }
    }
}
