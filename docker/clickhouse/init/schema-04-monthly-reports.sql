-- [F-K4] 月度个人复盘报告表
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
