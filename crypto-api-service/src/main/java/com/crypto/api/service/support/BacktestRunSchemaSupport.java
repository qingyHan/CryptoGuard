package com.crypto.api.service.support;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 回测模式只读检查；DDL 由发布迁移维护，避免 MySQL 隐式提交打断业务事务。 */
@Component
public class BacktestRunSchemaSupport {

    private final JdbcTemplate jdbcTemplate;

    public BacktestRunSchemaSupport(@Qualifier("mysqlJdbcTemplate") JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isResultJsonColumnAvailable() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'backtest_runs' AND COLUMN_NAME = 'result_json'",
                Integer.class);
        return count != null && count > 0;
    }
}
