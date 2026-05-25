-- [F-K3] 叙事性日报与周报历史记录表
CREATE TABLE IF NOT EXISTS crypto_data.cog_narrative_reports (
    report_id String,
    report_type Enum8('DAILY'=1, 'WEEKLY'=2),
    title String,
    content String,
    summary String,
    severity_distribution String,  -- JSON: { "HIGH": 5, "MEDIUM": 12, "LOW": 3 }
    generated_at DateTime DEFAULT now()
) ENGINE = ReplacingMergeTree(generated_at)
ORDER BY (report_type, report_id)
TTL generated_at + INTERVAL 180 DAY;
