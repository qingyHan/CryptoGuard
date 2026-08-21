-- Existing-installation migration for distributed controlled-training admission.
-- The exact released 20260807 schema does not contain this table; compatibility helpers only
-- make an inspected, partially applied migration repairable after an explicitly approved repair.

CREATE TABLE IF NOT EXISTS model_training_runs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    run_id VARCHAR(64) NOT NULL COMMENT '不可变训练运行ID',
    operator VARCHAR(64) NOT NULL COMMENT '人工发起人',
    status VARCHAR(32) NOT NULL COMMENT '运行状态: RUNNING/FAILED/REGISTERED_CANDIDATE',
    lease_token VARCHAR(64) NULL COMMENT '当前训练 attempt fencing token',
    heartbeat_at DATETIME(3) NULL COMMENT 'MySQL DB-time heartbeat',
    lease_expires_at DATETIME(3) NULL COMMENT 'MySQL DB-time lease expiry',
    lifecycle_deadline_at DATETIME(3) NULL COMMENT 'MySQL DB-time full lifecycle deadline',
    running_slot TINYINT GENERATED ALWAYS AS (
        CASE WHEN UPPER(status) = 'RUNNING' THEN 1 ELSE NULL END
    ) STORED COMMENT '全局单 RUNNING 槽位',
    request_json JSON NOT NULL COMMENT '受限请求快照',
    dataset_snapshot_json JSON COMMENT '经验证的数据集快照',
    training_dataset VARCHAR(512) COMMENT '真实标签数据集标识',
    training_window VARCHAR(255) COMMENT '可复现训练窗口',
    feature_version VARCHAR(128) COMMENT '特征版本',
    sample_count INT COMMENT '样本数',
    model_name VARCHAR(128) NOT NULL COMMENT '模型名称',
    model_version VARCHAR(128) NOT NULL COMMENT '模型版本',
    artifact_uri VARCHAR(512) COMMENT '受控产物路径',
    artifact_sha256 VARCHAR(128) COMMENT '产物哈希',
    scorecard_json JSON COMMENT '校验后的评分卡',
    failure_code VARCHAR(64) COMMENT '失败分类',
    failure_reason VARCHAR(512) COMMENT '失败原因',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    completed_at DATETIME(3) COMMENT '完成时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_model_training_run_id (run_id),
    UNIQUE KEY uk_model_training_running_slot (running_slot),
    INDEX idx_model_training_status (status, created_at),
    INDEX idx_model_training_lease (status, lease_expires_at),
    INDEX idx_model_training_model (model_name, model_version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '受控模型训练运行';

DROP PROCEDURE IF EXISTS sp_v20260809_add_or_require_column;
DROP PROCEDURE IF EXISTS sp_v20260809_add_or_require_running_slot;
DROP PROCEDURE IF EXISTS sp_v20260809_add_or_require_index;

DELIMITER //
CREATE PROCEDURE sp_v20260809_add_or_require_column(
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
          AND TABLE_NAME = 'model_training_runs'
          AND COLUMN_NAME = p_column_name
    ) THEN
        SET @ddl = CONCAT(
            'ALTER TABLE `model_training_runs` ADD COLUMN ',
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
      AND TABLE_NAME = 'model_training_runs'
      AND COLUMN_NAME = p_column_name;

    IF v_column_type <> LOWER(p_expected_type) OR v_is_nullable <> 'YES' THEN
        SET v_message = CONCAT('incompatible training lease column: ', p_column_name);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_message;
    END IF;
END //

CREATE PROCEDURE sp_v20260809_add_or_require_running_slot()
BEGIN
    DECLARE v_data_type VARCHAR(64);
    DECLARE v_is_nullable VARCHAR(3);
    DECLARE v_extra VARCHAR(255);
    DECLARE v_expression TEXT;

    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'model_training_runs'
          AND COLUMN_NAME = 'running_slot'
    ) THEN
        ALTER TABLE model_training_runs
            ADD COLUMN running_slot TINYINT
                GENERATED ALWAYS AS (
                    CASE WHEN UPPER(status) = 'RUNNING' THEN 1 ELSE NULL END
                ) STORED COMMENT '全局单 RUNNING 槽位'
                AFTER lease_expires_at;
    END IF;

    SELECT LOWER(DATA_TYPE), IS_NULLABLE, UPPER(EXTRA), LOWER(GENERATION_EXPRESSION)
      INTO v_data_type, v_is_nullable, v_extra, v_expression
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'model_training_runs'
      AND COLUMN_NAME = 'running_slot';

    IF v_data_type <> 'tinyint'
        OR v_is_nullable <> 'YES'
        OR v_extra NOT LIKE '%STORED GENERATED%'
        OR v_expression NOT LIKE '%upper%status%running%then%1%else%null%' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'incompatible generated column: running_slot';
    END IF;
END //

CREATE PROCEDURE sp_v20260809_add_or_require_index(
    IN p_index_name VARCHAR(64),
    IN p_non_unique INT,
    IN p_expected_columns TEXT,
    IN p_index_definition TEXT
)
BEGIN
    DECLARE v_non_unique INT;
    DECLARE v_index_type VARCHAR(16);
    DECLARE v_columns TEXT;
    DECLARE v_message VARCHAR(255);

    SELECT MIN(NON_UNIQUE), MIN(INDEX_TYPE),
           GROUP_CONCAT(
               CONCAT(COLUMN_NAME, ':', COALESCE(SUB_PART, ''), ':', COALESCE(COLLATION, ''))
               ORDER BY SEQ_IN_INDEX SEPARATOR ','
           )
      INTO v_non_unique, v_index_type, v_columns
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'model_training_runs'
      AND INDEX_NAME = p_index_name;

    IF v_columns IS NULL THEN
        SET @ddl = CONCAT('ALTER TABLE `model_training_runs` ADD ', p_index_definition);
        PREPARE migration_statement FROM @ddl;
        EXECUTE migration_statement;
        DEALLOCATE PREPARE migration_statement;
    ELSEIF v_non_unique <> p_non_unique
        OR UPPER(v_index_type) <> 'BTREE'
        OR v_columns <> p_expected_columns THEN
        SET v_message = CONCAT('incompatible training lease index: ', p_index_name);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_message;
    END IF;
END //
DELIMITER ;

CALL sp_v20260809_add_or_require_column(
    'lease_token',
    '`lease_token` VARCHAR(64) NULL COMMENT ''当前训练 attempt fencing token'' AFTER `status`',
    'varchar(64)'
);
CALL sp_v20260809_add_or_require_column(
    'heartbeat_at',
    '`heartbeat_at` DATETIME(3) NULL COMMENT ''MySQL DB-time heartbeat'' AFTER `lease_token`',
    'datetime(3)'
);
CALL sp_v20260809_add_or_require_column(
    'lease_expires_at',
    '`lease_expires_at` DATETIME(3) NULL COMMENT ''MySQL DB-time lease expiry'' AFTER `heartbeat_at`',
    'datetime(3)'
);
CALL sp_v20260809_add_or_require_running_slot();

-- Adding the generated-slot unique key deliberately fails when multiple historical RUNNING
-- rows exist. Operators must reconcile those rows to terminal states before approved repair.
CALL sp_v20260809_add_or_require_index(
    'uk_model_training_running_slot',
    0,
    'running_slot::A',
    'UNIQUE KEY `uk_model_training_running_slot` (`running_slot`)'
);
CALL sp_v20260809_add_or_require_index(
    'idx_model_training_lease',
    1,
    'status::A,lease_expires_at::A',
    'INDEX `idx_model_training_lease` (`status`, `lease_expires_at`)'
);

DROP PROCEDURE sp_v20260809_add_or_require_index;
DROP PROCEDURE sp_v20260809_add_or_require_running_slot;
DROP PROCEDURE sp_v20260809_add_or_require_column;
