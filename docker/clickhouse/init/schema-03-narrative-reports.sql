-- 按订阅者归属追加的报告快照；旧开发表须重建，不迁移无归属报告。
CREATE TABLE IF NOT EXISTS cog_narrative_reports (
    report_id String,
    tenant_id UInt64,
    user_id UInt64,
    tenant_admin UInt8,
    report_type Enum8('DAILY'=1, 'WEEKLY'=2),
    window_start DateTime64(3, 'UTC'),
    window_end DateTime64(3, 'UTC'),
    alert_count UInt32,
    truncated UInt8,
    aggregation_mode Enum8('EMPTY'=1, 'SIDECAR'=2, 'DETERMINISTIC_FALLBACK'=3),
    title String,
    content String,
    summary String,
    severity_distribution String,  -- JSON: { "HIGH": 5, "MEDIUM": 12, "LOW": 3 }
    generated_at DateTime64(3, 'UTC') DEFAULT now64(3, 'UTC'),
    CONSTRAINT valid_scope CHECK tenant_id > 0 AND user_id > 0 AND tenant_admin IN (0, 1),
    CONSTRAINT valid_window CHECK window_start < window_end,
    CONSTRAINT valid_coverage CHECK alert_count <= 200 AND truncated IN (0, 1)
) ENGINE = MergeTree()
ORDER BY (tenant_id, user_id, report_type, generated_at, report_id)
TTL toDateTime(generated_at, 'UTC') + INTERVAL 180 DAY;
