-- 历史日志缺少行为发生时的租户，保留 NULL 供审计。
ALTER TABLE decision_journals
    ADD COLUMN tenant_id BIGINT NULL AFTER id,
    ADD INDEX idx_decision_journal_scope_time (tenant_id, user_id, created_at);
