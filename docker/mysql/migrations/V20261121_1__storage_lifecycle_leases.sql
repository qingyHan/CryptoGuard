-- 中断的清理允许重新执行；每轮执行有独立身份，迟到写回不得覆盖接管者。
ALTER TABLE lifecycle_job_runs
    ADD COLUMN claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN lease_until DATETIME(3) NULL,
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0,
    ADD INDEX idx_lifecycle_recovery (status, lease_until, id);
