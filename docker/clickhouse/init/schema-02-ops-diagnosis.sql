-- Ops Copilot 故障归因历史记录表
USE crypto_data;

CREATE TABLE IF NOT EXISTS cog_ops_diagnosis_records (
    event_time DateTime64(3),
    service_name String,
    error_message String,
    stack_trace String,
    cpu_usage Float32,
    memory_usage Float32,
    jvm_heap_usage Float32,
    git_diff_summary String DEFAULT '' COMMENT 'Deprecated: retained for existing table compatibility',
    runtime_evidence String DEFAULT '',
    cause String,
    confidence Float32,
    suggested_action String,
    remediation_steps Array(String),
    created_at DateTime DEFAULT now()
) ENGINE = ReplacingMergeTree(created_at)
ORDER BY (event_time, service_name)
TTL created_at + INTERVAL 90 DAY;

ALTER TABLE cog_ops_diagnosis_records
    ADD COLUMN IF NOT EXISTS runtime_evidence String DEFAULT '' AFTER git_diff_summary;
