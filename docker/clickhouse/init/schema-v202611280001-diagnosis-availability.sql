-- 未观测和调用失败必须可区分，不将缺失指标或诊断伪造为零值。
ALTER TABLE cog_ops_diagnosis_records
    MODIFY COLUMN cpu_usage Nullable(Float32),
    MODIFY COLUMN memory_usage Nullable(Float32),
    MODIFY COLUMN jvm_heap_usage Nullable(Float32);

ALTER TABLE ads_dq_diagnosis
    MODIFY COLUMN cause Nullable(Enum8('clock_skew'=1, 'format_drift'=2, 'seq_gap'=3, 'cross_disagree'=4, 'latency_spike'=5, 'invalid_payload'=6, 'low_dq_score'=7, 'unknown'=99)),
    MODIFY COLUMN confidence Nullable(Float32),
    MODIFY COLUMN suggested_action Nullable(String),
    ADD COLUMN IF NOT EXISTS execution_path LowCardinality(String) DEFAULT 'LEGACY_UNVERIFIED',
    ADD COLUMN IF NOT EXISTS degraded_reason String DEFAULT '';
