-- Existing-installation migration for immutable backtest-to-paper provenance.
-- The exact supported starting point is the released 20260807 schema documented in README.md.

DROP PROCEDURE IF EXISTS sp_v20260808_add_or_require_column;
DROP PROCEDURE IF EXISTS sp_v20260808_add_or_require_unique_index;

DELIMITER //
CREATE PROCEDURE sp_v20260808_add_or_require_column(
    IN p_column_name VARCHAR(64),
    IN p_column_definition TEXT,
    IN p_expected_type VARCHAR(64)
)
BEGIN
    DECLARE v_column_type VARCHAR(64);
    DECLARE v_is_nullable VARCHAR(3);
    DECLARE v_message VARCHAR(255);

    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'paper_trading_position'
          AND COLUMN_NAME = p_column_name
    ) THEN
        SET @ddl = CONCAT(
            'ALTER TABLE `paper_trading_position` ADD COLUMN ',
            p_column_definition
        );
        PREPARE migration_statement FROM @ddl;
        EXECUTE migration_statement;
        DEALLOCATE PREPARE migration_statement;
    END IF;

    SELECT LOWER(COLUMN_TYPE), IS_NULLABLE
      INTO v_column_type, v_is_nullable
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'paper_trading_position'
      AND COLUMN_NAME = p_column_name;

    IF v_column_type <> LOWER(p_expected_type) OR v_is_nullable <> 'YES' THEN
        SET v_message = CONCAT('incompatible paper provenance column: ', p_column_name);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_message;
    END IF;
END //

CREATE PROCEDURE sp_v20260808_add_or_require_unique_index()
BEGIN
    DECLARE v_non_unique INT;
    DECLARE v_index_type VARCHAR(16);
    DECLARE v_columns TEXT;

    SELECT MIN(NON_UNIQUE), MIN(INDEX_TYPE),
           GROUP_CONCAT(
               CONCAT(COLUMN_NAME, ':', COALESCE(SUB_PART, ''), ':', COALESCE(COLLATION, ''))
               ORDER BY SEQ_IN_INDEX SEPARATOR ','
           )
      INTO v_non_unique, v_index_type, v_columns
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'paper_trading_position'
      AND INDEX_NAME = 'uk_paper_source_owner_run';

    IF v_columns IS NULL THEN
        ALTER TABLE paper_trading_position
            ADD UNIQUE KEY uk_paper_source_owner_run
                (tenant_id, source_owner_key, source_backtest_run_id);
    ELSEIF v_non_unique <> 0
        OR UPPER(v_index_type) <> 'BTREE'
        OR v_columns <> 'tenant_id::A,source_owner_key::A,source_backtest_run_id::A' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'incompatible index: uk_paper_source_owner_run';
    END IF;
END //
DELIMITER ;

CALL sp_v20260808_add_or_require_column(
    'source_backtest_run_id',
    '`source_backtest_run_id` VARCHAR(64) NULL COMMENT ''创建来源回测运行ID'' AFTER `data_freshness_ms`',
    'varchar(64)'
);
CALL sp_v20260808_add_or_require_column(
    'source_data_version',
    '`source_data_version` VARCHAR(128) NULL COMMENT ''来源回测数据版本'' AFTER `source_backtest_run_id`',
    'varchar(128)'
);
CALL sp_v20260808_add_or_require_column(
    'source_code_version',
    '`source_code_version` VARCHAR(128) NULL COMMENT ''来源回测构建版本'' AFTER `source_data_version`',
    'varchar(128)'
);
CALL sp_v20260808_add_or_require_column(
    'source_owner_key',
    '`source_owner_key` VARCHAR(80) NULL COMMENT ''来源账户规范化归属键'' AFTER `source_code_version`',
    'varchar(80)'
);

UPDATE paper_trading_position
SET source_owner_key = CASE
    WHEN user_id IS NULL THEN 'SYSTEM'
    ELSE CONCAT('USER:', user_id)
END
WHERE source_backtest_run_id IS NOT NULL
  AND source_backtest_run_id <> ''
  AND (source_owner_key IS NULL OR source_owner_key = '');

-- Adding the unique key deliberately fails if historical ownership claims are duplicated.
CALL sp_v20260808_add_or_require_unique_index();

DROP PROCEDURE sp_v20260808_add_or_require_unique_index;
DROP PROCEDURE sp_v20260808_add_or_require_column;
