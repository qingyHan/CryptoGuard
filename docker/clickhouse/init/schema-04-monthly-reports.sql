-- 月度个人复盘报告表
CREATE TABLE IF NOT EXISTS crypto_data.user_monthly_reports (
    report_id String,
    user_id Int64,
    year_month String,          -- "2026-05"
    content String,
    cognitive_score Float32 DEFAULT 0,    -- deprecated compatibility column; no longer populated
    verdict_accuracy Float32 DEFAULT 0,   -- deprecated compatibility column; ACCEPT rate was not accuracy
    feedback_metric_status LowCardinality(String) DEFAULT 'UNAVAILABLE',
    feedback_sample_count UInt64 DEFAULT 0,
    recommendation_acceptance_rate Float32 DEFAULT 0,
    created_at DateTime DEFAULT now()
) ENGINE = ReplacingMergeTree(created_at)
ORDER BY (user_id, year_month);

ALTER TABLE crypto_data.user_monthly_reports
    ADD COLUMN IF NOT EXISTS feedback_metric_status LowCardinality(String) DEFAULT 'UNAVAILABLE';

ALTER TABLE crypto_data.user_monthly_reports
    ADD COLUMN IF NOT EXISTS feedback_sample_count UInt64 DEFAULT 0;

ALTER TABLE crypto_data.user_monthly_reports
    ADD COLUMN IF NOT EXISTS recommendation_acceptance_rate Float32 DEFAULT 0;

-- 旧报告无法验证租户归属，保留原表并为新报告使用独立合并键。
CREATE TABLE IF NOT EXISTS crypto_data.tenant_monthly_reports (
    report_id String,
    tenant_id Int64,
    user_id Int64,
    year_month String,
    content String,
    feedback_metric_status LowCardinality(String),
    feedback_sample_count UInt64,
    recommendation_acceptance_rate Float32,
    created_at DateTime64(3) DEFAULT now64(3)
) ENGINE = ReplacingMergeTree(created_at)
ORDER BY (tenant_id, user_id, year_month);
