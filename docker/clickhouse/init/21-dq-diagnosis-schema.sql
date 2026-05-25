-- ========================================
-- ClickHouse DDL for Data Intelligence Support Pillar One (3.1)
-- Table for DQ Causal Diagnosis & Self-Healing Recommendations
-- ========================================

CREATE DATABASE IF NOT EXISTS crypto_data;

USE crypto_data;

CREATE TABLE IF NOT EXISTS ads_dq_diagnosis (
    event_time DateTime64(3) CODEC(DoubleDelta, ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    source String CODEC(ZSTD(3)),
    cause Enum8('clock_skew'=1, 'format_drift'=2, 'seq_gap'=3, 'cross_disagree'=4, 'latency_spike'=5, 'unknown'=99) CODEC(ZSTD(3)),
    confidence Float32 CODEC(ZSTD(3)),
    suggested_action String CODEC(ZSTD(3)),
    evidence_refs Array(String) CODEC(ZSTD(3)),
    auto_executed Bool CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(created_at)
ORDER BY (event_time, symbol, source)
TTL created_at + INTERVAL 90 DAY;
