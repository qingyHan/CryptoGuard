-- Expand migration for the DB-authoritative full controlled-training lifecycle deadline.
-- Apply before deploying writers that require lifecycle fencing.

DROP PROCEDURE IF EXISTS sp_v20260810_add_or_require_lifecycle_deadline;

DELIMITER //
CREATE PROCEDURE sp_v20260810_add_or_require_lifecycle_deadline()
BEGIN
    DECLARE v_column_type VARCHAR(64);

    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'model_training_runs'
          AND COLUMN_NAME = 'lifecycle_deadline_at'
    ) THEN
        ALTER TABLE model_training_runs
            ADD COLUMN lifecycle_deadline_at DATETIME(3) NULL
                COMMENT 'MySQL DB-time full lifecycle deadline'
                AFTER lease_expires_at;
    END IF;

    SELECT LOWER(COLUMN_TYPE)
      INTO v_column_type
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'model_training_runs'
      AND COLUMN_NAME = 'lifecycle_deadline_at';

    IF v_column_type <> 'datetime(3)' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'incompatible training lifecycle column: lifecycle_deadline_at';
    END IF;
END //
DELIMITER ;

CALL sp_v20260810_add_or_require_lifecycle_deadline();
DROP PROCEDURE sp_v20260810_add_or_require_lifecycle_deadline;

-- Historical RUNNING rows predate the lifecycle contract and cannot be trusted.
UPDATE model_training_runs
SET status = 'FAILED',
    failure_code = 'TRAINING_TIMEOUT',
    failure_reason = 'historical running training lacks a lifecycle deadline',
    completed_at = NOW(3),
    updated_at = NOW(3)
WHERE status = 'RUNNING' AND lifecycle_deadline_at IS NULL;

UPDATE model_training_runs
SET lifecycle_deadline_at = COALESCE(completed_at, updated_at, created_at, NOW(3))
WHERE lifecycle_deadline_at IS NULL;

ALTER TABLE model_training_runs
    MODIFY COLUMN lifecycle_deadline_at DATETIME(3) NOT NULL
        COMMENT 'MySQL DB-time full lifecycle deadline';

CREATE TABLE IF NOT EXISTS model_shadow_comparisons (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    comparison_id VARCHAR(64) NOT NULL COMMENT '影子比较ID',
    training_run_id VARCHAR(64) NOT NULL COMMENT '已验证训练运行ID',
    baseline_model_name VARCHAR(128) NOT NULL COMMENT '基线模型名称',
    baseline_model_version VARCHAR(128) NOT NULL COMMENT '基线模型版本',
    candidate_model_name VARCHAR(128) NOT NULL COMMENT '候选模型名称',
    candidate_model_version VARCHAR(128) NOT NULL COMMENT '候选模型版本',
    feature_snapshot_ref VARCHAR(255) NOT NULL COMMENT '只读特征快照引用',
    coverage_count INT NOT NULL COMMENT '可比较快照数量',
    difference_rate DOUBLE NOT NULL COMMENT '预测差异率',
    failure_rate DOUBLE NOT NULL COMMENT '影子推断失败率',
    details_json JSON COMMENT '只读比较明细',
    operator VARCHAR(64) NOT NULL COMMENT '记录人',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_model_shadow_comparison_id (comparison_id),
    INDEX idx_model_shadow_training_run (training_run_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '模型只读影子比较';
