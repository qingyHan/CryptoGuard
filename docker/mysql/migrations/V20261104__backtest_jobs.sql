-- 回测任务（FR-13）：提交后在 API 的有界线程池中执行，状态与结果引用落库，便于轮询、取消与重启后识别失联任务。
-- 可重复执行：表已存在时不做任何改动。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS backtest_jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    job_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '任务ID（32 位十六进制）',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT NULL COMMENT '提交用户ID',
    status VARCHAR(16) NOT NULL COMMENT 'QUEUED / RUNNING / SUCCEEDED / FAILED / CANCELLED',
    phase VARCHAR(32) NOT NULL COMMENT 'QUEUED / LOADING_DATA / RUNNING_STRATEGY / PERSISTING / DONE',
    cancel_requested TINYINT(1) NOT NULL DEFAULT 0 COMMENT '已请求取消（运行中的任务在下一个检查点停止）',
    params_json TEXT NOT NULL COMMENT '提交的回测参数(JSON)',
    run_id VARCHAR(64) NULL COMMENT '成功时的回测运行ID（backtest_runs.run_id）',
    data_source VARCHAR(64) NULL COMMENT '成功时实际读取的数据源',
    engine_mode VARCHAR(32) NULL COMMENT '成功时的引擎模式',
    data_version VARCHAR(128) NULL COMMENT '成功时的数据版本',
    error_code INT NULL COMMENT '失败时的业务码',
    error_message VARCHAR(512) NULL COMMENT '失败原因（只含面向用户的业务原因）',
    instance_id VARCHAR(80) NOT NULL COMMENT '执行该任务的 API 实例',
    created_at DATETIME(3) NOT NULL COMMENT '提交时间(UTC)',
    started_at DATETIME(3) NULL COMMENT '开始执行时间(UTC)',
    finished_at DATETIME(3) NULL COMMENT '结束时间(UTC)',
    heartbeat_at DATETIME(3) NOT NULL COMMENT '执行实例最近一次心跳(UTC)',
    UNIQUE KEY uk_backtest_job_id (job_id),
    INDEX idx_backtest_job_owner_status (tenant_id, user_id, status),
    INDEX idx_backtest_job_status_heartbeat (status, heartbeat_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '回测任务';
