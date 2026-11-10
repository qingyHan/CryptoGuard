-- ========================================
-- ODS / DWD / DWS / ADS 分层的唯一规范 schema
-- 使用场景：
-- 1. ClickHouse Docker 初始化目录（`/docker-entrypoint-initdb.d`）
-- 2. API 的 ClickHouseSchemaInitializer classpath 初始化
--
-- 注意：
-- Docker 可能独立执行本文件，因此数据库选择语句必须保持自包含。
-- ========================================

CREATE DATABASE IF NOT EXISTS crypto_data;

USE crypto_data;

CREATE TABLE IF NOT EXISTS ods_trade_raw (
    exchange String CODEC(ZSTD(3)),
    source_symbol String CODEC(ZSTD(3)),
    std_symbol String CODEC(ZSTD(3)),
    event_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    ingest_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    trade_id String CODEC(ZSTD(3)),
    side String CODEC(ZSTD(3)),
    price Decimal(18, 8) CODEC(ZSTD(3)),
    qty Decimal(18, 8) CODEC(ZSTD(3)),
    quote_qty Decimal(20, 8) CODEC(ZSTD(3)),
    latency_ms UInt32 CODEC(T64, ZSTD(3)),
    dq_score Decimal(5, 4) CODEC(ZSTD(3)),
    raw_json String CODEC(ZSTD(3))
-- ODS 有意保留普通 MergeTree：raw 层是"采集到什么就是什么"的审计快照，
-- Flink sink 为 at-least-once，故障恢复重放产生的重复行在此层属于可接受事实；
-- 去重在 DWD 层（ReplacingMergeTree）完成，指标类查询一律走 DWD 而非 ODS。
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time)
TTL event_time + INTERVAL 30 DAY;

CREATE TABLE IF NOT EXISTS dwd_trade_norm (
    exchange String CODEC(ZSTD(3)),
    source_symbol String CODEC(ZSTD(3)),
    std_symbol String CODEC(ZSTD(3)),
    event_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    ingest_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    event_id String CODEC(ZSTD(3)),
    trade_id String CODEC(ZSTD(3)),
    side String CODEC(ZSTD(3)),
    price Decimal(18, 8) CODEC(ZSTD(3)),
    qty Decimal(18, 8) CODEC(ZSTD(3)),
    quote_qty Decimal(20, 8) CODEC(ZSTD(3)),
    latency_ms UInt32 CODEC(T64, ZSTD(3)),
    dq_score Decimal(5, 4) CODEC(ZSTD(3))
-- ClickHouse sink 是 at-least-once（见 AbstractClickHouseSinkWriter），
-- Flink 故障恢复会重放已 flush 未 ack 的 batch。DWD 层用 ReplacingMergeTree 按
-- (std_symbol, event_time, exchange, event_id) 排序键去重，版本列 ingest_time
-- （后到的重放行覆盖先行）。排序键前缀保持 (std_symbol, event_time) 不影响范围扫描。
-- 注意：Replacing 去重发生在后台 merge，强一致读需 FINAL 或 GROUP BY 去重口径。
) ENGINE = ReplacingMergeTree(ingest_time)
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time, exchange, event_id)
TTL event_time + INTERVAL 60 DAY;

CREATE TABLE IF NOT EXISTS dws_fused_ticker_1s (
    std_symbol String CODEC(ZSTD(3)),
    fused_price Decimal(18, 8) CODEC(ZSTD(3)),
    source_prices Map(String, Decimal(18, 8)),
    source_weights Map(String, Decimal(10, 6)),
    confidence Decimal(5, 4) CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3))
-- (std_symbol, ts) 即自然键（每秒每标的一行融合价）。重放产生的同键
-- 重复行由 ReplacingMergeTree 去重；无版本列 = 任意保留一行（融合计算确定性，
-- 同输入重算结果一致，保留哪行等价）。
) ENGINE = ReplacingMergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 30 DAY
-- 1s 高频写入表最易在硬重启时产生 broken part，表级容错放宽到 500
SETTINGS max_suspicious_broken_parts = 500;

CREATE TABLE IF NOT EXISTS dws_depth_liquidity_1m (
    exchange LowCardinality(String) CODEC(ZSTD(3)),
    std_symbol String CODEC(ZSTD(3)),
    window_start DateTime CODEC(DoubleDelta, ZSTD(3)),
    window_end DateTime CODEC(DoubleDelta, ZSTD(3)),
    avg_relative_spread Decimal(18, 12) CODEC(ZSTD(3)),
    max_relative_spread Decimal(18, 12) CODEC(ZSTD(3)),
    avg_imbalance Decimal(18, 12) CODEC(ZSTD(3)),
    max_abs_imbalance Decimal(18, 12) CODEC(ZSTD(3)),
    avg_bid_depth_base_qty Decimal(30, 12) CODEC(ZSTD(3)),
    avg_ask_depth_base_qty Decimal(30, 12) CODEC(ZSTD(3)),
    min_total_depth_base_qty Decimal(30, 12) CODEC(ZSTD(3)),
    avg_total_depth_base_qty Decimal(30, 12) CODEC(ZSTD(3)),
    last_total_depth_base_qty Decimal(30, 12) CODEC(ZSTD(3)),
    depth_drop_ratio Decimal(18, 12) CODEC(ZSTD(3)),
    sample_count UInt64 CODEC(T64, ZSTD(3)),
    latest_event_time DateTime64(3) CODEC(DoubleDelta, ZSTD(3)),
    latest_update_id UInt64 CODEC(T64, ZSTD(3)),
    max_event_lag_ms UInt64 CODEC(T64, ZSTD(3)),
    latest_mid_price Decimal(30, 12) CODEC(ZSTD(3)),
    processed_at DateTime64(3) CODEC(DoubleDelta, ZSTD(3))
-- Flink JDBC sink 是 at-least-once；同一交易所、标的、分钟窗口是自然键。
) ENGINE = ReplacingMergeTree(processed_at)
PARTITION BY toYYYYMM(window_start)
ORDER BY (exchange, std_symbol, window_start)
TTL window_start + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS dws_funding_rate_1h (
    exchange LowCardinality(String) CODEC(ZSTD(3)),
    std_symbol String CODEC(ZSTD(3)),
    exchange_symbol String CODEC(ZSTD(3)),
    bucket_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    observed_at DateTime64(3) CODEC(DoubleDelta, ZSTD(3)),
    funding_interval_hours UInt8 CODEC(T64, ZSTD(3)),
    funding_rate Decimal(18, 12) CODEC(ZSTD(3)),
    annualized_rate Decimal(18, 12) CODEC(ZSTD(3)),
    mark_price Decimal(30, 12) CODEC(ZSTD(3)),
    index_price Decimal(30, 12) CODEC(ZSTD(3)),
    basis Decimal(30, 12) CODEC(ZSTD(3)),
    basis_rate Decimal(18, 12) CODEC(ZSTD(3)),
    next_funding_time Nullable(DateTime64(3)) CODEC(DoubleDelta, ZSTD(3)),
    source LowCardinality(String) CODEC(ZSTD(3)),
    processed_at DateTime64(3) CODEC(DoubleDelta, ZSTD(3))
-- 多副本调度由协调器收敛；表仍以版本列和自然小时键承接故障重放。
) ENGINE = ReplacingMergeTree(processed_at)
PARTITION BY toYYYYMM(bucket_time)
ORDER BY (exchange, std_symbol, bucket_time)
TTL bucket_time + INTERVAL 730 DAY;

CREATE TABLE IF NOT EXISTS dws_kline_1m (
    std_symbol String CODEC(ZSTD(3)),
    open_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    close_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    open Decimal(18, 8) CODEC(ZSTD(3)),
    high Decimal(18, 8) CODEC(ZSTD(3)),
    low Decimal(18, 8) CODEC(ZSTD(3)),
    close Decimal(18, 8) CODEC(ZSTD(3)),
    volume Decimal(28, 8) CODEC(ZSTD(3)),
    quote_volume Decimal(30, 8) CODEC(ZSTD(3)),
    trades UInt32 CODEC(T64, ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 90 DAY;

CREATE TABLE IF NOT EXISTS dws_kline_5m (
    std_symbol String CODEC(ZSTD(3)),
    open_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    close_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    open Decimal(18, 8) CODEC(ZSTD(3)),
    high Decimal(18, 8) CODEC(ZSTD(3)),
    low Decimal(18, 8) CODEC(ZSTD(3)),
    close Decimal(18, 8) CODEC(ZSTD(3)),
    volume Decimal(28, 8) CODEC(ZSTD(3)),
    quote_volume Decimal(30, 8) CODEC(ZSTD(3)),
    trades UInt32 CODEC(T64, ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS dws_kline_15m (
    std_symbol String CODEC(ZSTD(3)),
    open_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    close_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    open Decimal(18, 8) CODEC(ZSTD(3)),
    high Decimal(18, 8) CODEC(ZSTD(3)),
    low Decimal(18, 8) CODEC(ZSTD(3)),
    close Decimal(18, 8) CODEC(ZSTD(3)),
    volume Decimal(28, 8) CODEC(ZSTD(3)),
    quote_volume Decimal(30, 8) CODEC(ZSTD(3)),
    trades UInt32 CODEC(T64, ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 365 DAY;

CREATE TABLE IF NOT EXISTS dws_kline_1h (
    std_symbol String CODEC(ZSTD(3)),
    open_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    close_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    open Decimal(18, 8) CODEC(ZSTD(3)),
    high Decimal(18, 8) CODEC(ZSTD(3)),
    low Decimal(18, 8) CODEC(ZSTD(3)),
    close Decimal(18, 8) CODEC(ZSTD(3)),
    volume Decimal(28, 8) CODEC(ZSTD(3)),
    quote_volume Decimal(30, 8) CODEC(ZSTD(3)),
    trades UInt32 CODEC(T64, ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 730 DAY;

CREATE TABLE IF NOT EXISTS ads_feature_snapshot_1m (
    std_symbol String CODEC(ZSTD(3)),
    timeframe String DEFAULT '1m' CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3)),
    rsi Decimal(10, 4) CODEC(ZSTD(3)),
    macd Decimal(10, 6) CODEC(ZSTD(3)),
    vol Decimal(18, 8) CODEC(ZSTD(3)),
    macd_ratio Nullable(Decimal(18, 10)) CODEC(ZSTD(3)),
    realized_volatility_20 Nullable(Decimal(18, 10)) CODEC(ZSTD(3)),
    trend String CODEC(ZSTD(3)),
    feature_version String DEFAULT 'technical-1m' CODEC(ZSTD(3)),
    source_window_start DateTime DEFAULT ts CODEC(DoubleDelta, ZSTD(3)),
    source_window_end DateTime DEFAULT ts CODEC(DoubleDelta, ZSTD(3)),
    lookback_bars UInt16 DEFAULT 0 CODEC(T64, ZSTD(3)),
    feature_set_hash String DEFAULT '' CODEC(ZSTD(3)),
    closed_at Nullable(DateTime) CODEC(DoubleDelta, ZSTD(3)),
    available_at Nullable(DateTime) CODEC(DoubleDelta, ZSTD(3)),
    feature_spec_digest String DEFAULT '' CODEC(ZSTD(3)),
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_rsi rsi TYPE minmax GRANULARITY 4,
    INDEX idx_trend trend TYPE set(10) GRANULARITY 4,
    INDEX idx_timeframe timeframe TYPE set(10) GRANULARITY 4,
    INDEX idx_feature_version feature_version TYPE set(20) GRANULARITY 4
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, timeframe, ts, feature_version)
TTL ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ads_model_signal_1m (
    std_symbol String,
    timeframe String DEFAULT '1m',
    ts DateTime,
    model_name String,
    signal String,
    score Decimal(8, 6),
    model_version String DEFAULT '',
    feature_version String DEFAULT 'technical-1m',
    feature_ts DateTime DEFAULT ts,
    training_window String DEFAULT '',
    updated_at DateTime DEFAULT now()
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, timeframe, ts, model_name, model_version, feature_version)
TTL ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ads_model_signal_active_1m (
    std_symbol String CODEC(ZSTD(3)),
    timeframe String DEFAULT '1m' CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3)),
    model_name String CODEC(ZSTD(3)),
    signal String CODEC(ZSTD(3)),
    score Decimal(8, 6) CODEC(ZSTD(3)),
    gate_status String CODEC(ZSTD(3)),
    gate_action String CODEC(ZSTD(3)),
    recommendation_status String CODEC(ZSTD(3)),
    model_version String DEFAULT '' CODEC(ZSTD(3)),
    feature_version String DEFAULT 'technical-1m' CODEC(ZSTD(3)),
    feature_ts DateTime DEFAULT ts CODEC(DoubleDelta, ZSTD(3)),
    training_window String DEFAULT '' CODEC(ZSTD(3)),
    updated_at DateTime CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_active_model model_name TYPE set(20) GRANULARITY 4,
    INDEX idx_active_timeframe timeframe TYPE set(10) GRANULARITY 4,
    INDEX idx_gate_status gate_status TYPE set(10) GRANULARITY 4,
    INDEX idx_active_model_version model_version TYPE set(20) GRANULARITY 4
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, timeframe, ts)
TTL ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ads_model_drift_1h (
    std_symbol String,
    ts DateTime,
    model_name String,
    drift_score Decimal(8, 6),
    rsi_shift Decimal(8, 6),
    macd_shift Decimal(8, 6),
    vol_shift Decimal(8, 6),
    status String,
    updated_at DateTime DEFAULT now()
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts, model_name)
TTL ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ads_signal_outcome_eval_1m (
    std_symbol String CODEC(ZSTD(3)),
    timeframe String DEFAULT '1m' CODEC(ZSTD(3)),
    signal_ts DateTime CODEC(DoubleDelta, ZSTD(3)),
    model_name String CODEC(ZSTD(3)),
    signal String CODEC(ZSTD(3)),
    score Decimal(8, 6) CODEC(ZSTD(3)),
    horizon_minutes UInt16 CODEC(T64, ZSTD(3)),
    evaluated_at DateTime CODEC(DoubleDelta, ZSTD(3)),
    entry_price Decimal(18, 8) CODEC(ZSTD(3)),
    exit_price Decimal(18, 8) CODEC(ZSTD(3)),
    return_bps Decimal(12, 4) CODEC(ZSTD(3)),
    aligned_return_bps Decimal(12, 4) CODEC(ZSTD(3)),
    max_adverse_excursion_bps Decimal(12, 4) CODEC(ZSTD(3)),
    outcome String CODEC(ZSTD(3)),
    INDEX idx_model model_name TYPE set(20) GRANULARITY 4,
    INDEX idx_outcome outcome TYPE set(10) GRANULARITY 4
) ENGINE = ReplacingMergeTree(evaluated_at)
PARTITION BY toYYYYMMDD(signal_ts)
ORDER BY (std_symbol, timeframe, model_name, signal_ts, horizon_minutes)
TTL signal_ts + INTERVAL 180 DAY;

ALTER TABLE ads_signal_outcome_eval_1m
    ADD COLUMN IF NOT EXISTS max_adverse_excursion_bps Decimal(12, 4) CODEC(ZSTD(3)) AFTER aligned_return_bps;

CREATE TABLE IF NOT EXISTS ads_dq_event_quarantine (
    exchange String CODEC(ZSTD(3)),
    source_symbol String CODEC(ZSTD(3)),
    std_symbol String CODEC(ZSTD(3)),
    event_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    quarantined_at DateTime CODEC(DoubleDelta, ZSTD(3)),
    trade_id String CODEC(ZSTD(3)),
    side String CODEC(ZSTD(3)),
    price Decimal(18, 8) CODEC(ZSTD(3)),
    qty Decimal(18, 8) CODEC(ZSTD(3)),
    quote_qty Decimal(20, 8) CODEC(ZSTD(3)),
    latency_ms UInt32 CODEC(T64, ZSTD(3)),
    dq_score Decimal(5, 4) CODEC(ZSTD(3)),
    reason_code String CODEC(ZSTD(3)),
    reason_detail String CODEC(ZSTD(3)),
    stage String CODEC(ZSTD(3)),
    raw_event_json String CODEC(ZSTD(3)),
    INDEX idx_reason_code reason_code TYPE set(20) GRANULARITY 4,
    INDEX idx_exchange exchange TYPE set(20) GRANULARITY 4
) ENGINE = ReplacingMergeTree(quarantined_at)
PARTITION BY toYYYYMMDD(quarantined_at)
ORDER BY (std_symbol, event_time, reason_code, cityHash64(raw_event_json))
TTL quarantined_at + INTERVAL 60 DAY;

CREATE TABLE IF NOT EXISTS ads_dq_metrics_1m (
    ts DateTime,
    avg_score Decimal(6, 4),
    missing_rate Decimal(8, 6),
    outlier_rate Decimal(8, 6),
    coverage Decimal(8, 6),
    total_events UInt64,
    outliers UInt64
) ENGINE = ReplacingMergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY ts
TTL ts + INTERVAL 90 DAY;

CREATE TABLE IF NOT EXISTS ads_source_health_1m (
    ts DateTime,
    global_coverage Decimal(8, 6),
    healthy_symbols UInt32,
    degraded_symbols UInt32,
    active_symbols UInt32,
    tracked_symbols UInt32,
    source_okx_active UInt32,
    source_binance_active UInt32,
    source_bybit_active UInt32,
    status String
) ENGINE = ReplacingMergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY ts
TTL ts + INTERVAL 90 DAY;

CREATE TABLE IF NOT EXISTS ads_arbitrage_alerts (
    symbol String CODEC(ZSTD(3)),
    detected_at DateTime CODEC(DoubleDelta, ZSTD(3)),
    high_exchange String CODEC(ZSTD(3)),
    high_price Decimal(18, 8) CODEC(ZSTD(3)),
    low_exchange String CODEC(ZSTD(3)),
    low_price Decimal(18, 8) CODEC(ZSTD(3)),
    spread Decimal(18, 8) CODEC(ZSTD(3)),
    spread_pct Decimal(10, 8) CODEC(ZSTD(3)),
    duration_ms UInt64 CODEC(T64, ZSTD(3)),
    exchange_count UInt8,
    INDEX idx_symbol symbol TYPE set(50) GRANULARITY 4,
    INDEX idx_spread_pct spread_pct TYPE minmax GRANULARITY 4
) ENGINE = ReplacingMergeTree()
PARTITION BY toYYYYMM(detected_at)
ORDER BY (symbol, detected_at, high_exchange, low_exchange, high_price, low_price, duration_ms)
TTL detected_at + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ods_onchain_transfer_raw (
    chain String CODEC(ZSTD(3)),
    tx_hash String CODEC(ZSTD(3)),
    log_index UInt32 CODEC(T64, ZSTD(3)),
    asset String CODEC(ZSTD(3)),
    block_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    ingest_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    from_address String CODEC(ZSTD(3)),
    to_address String CODEC(ZSTD(3)),
    amount Decimal(38, 18) CODEC(ZSTD(3)),
    amount_usd Decimal(24, 8) CODEC(ZSTD(3)),
    source String CODEC(ZSTD(3)),
    raw_json String CODEC(ZSTD(3))
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(block_time)
ORDER BY (chain, asset, block_time, tx_hash, log_index)
TTL block_time + INTERVAL 90 DAY;

CREATE TABLE IF NOT EXISTS dwd_onchain_transfer_norm (
    chain String CODEC(ZSTD(3)),
    tx_hash String CODEC(ZSTD(3)),
    log_index UInt32 CODEC(T64, ZSTD(3)),
    asset String CODEC(ZSTD(3)),
    std_symbol String CODEC(ZSTD(3)),
    block_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    ingest_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    from_address String CODEC(ZSTD(3)),
    to_address String CODEC(ZSTD(3)),
    from_label String CODEC(ZSTD(3)),
    to_label String CODEC(ZSTD(3)),
    direction String CODEC(ZSTD(3)),
    amount Decimal(38, 18) CODEC(ZSTD(3)),
    amount_usd Decimal(24, 8) CODEC(ZSTD(3)),
    confidence Decimal(6, 4) CODEC(ZSTD(3)),
    source String CODEC(ZSTD(3)),
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_onchain_symbol std_symbol TYPE set(100) GRANULARITY 4,
    INDEX idx_onchain_direction direction TYPE set(10) GRANULARITY 4
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMMDD(block_time)
ORDER BY (std_symbol, block_time, tx_hash, log_index)
TTL block_time + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS dws_onchain_exchange_flow_1h (
    std_symbol String CODEC(ZSTD(3)),
    chain String CODEC(ZSTD(3)),
    window_start DateTime CODEC(DoubleDelta, ZSTD(3)),
    inflow_usd Decimal(24, 8) CODEC(ZSTD(3)),
    outflow_usd Decimal(24, 8) CODEC(ZSTD(3)),
    netflow_usd Decimal(24, 8) CODEC(ZSTD(3)),
    transfer_count UInt64 CODEC(T64, ZSTD(3)),
    whale_count UInt64 CODEC(T64, ZSTD(3)),
    source_count UInt32 CODEC(T64, ZSTD(3)),
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_flow_symbol std_symbol TYPE set(100) GRANULARITY 4
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMM(window_start)
ORDER BY (std_symbol, chain, window_start)
TTL window_start + INTERVAL 365 DAY;

CREATE TABLE IF NOT EXISTS ads_onchain_exchange_flow_1h (
    std_symbol String CODEC(ZSTD(3)),
    window_start DateTime CODEC(DoubleDelta, ZSTD(3)),
    inflow_usd Decimal(24, 8) CODEC(ZSTD(3)),
    outflow_usd Decimal(24, 8) CODEC(ZSTD(3)),
    netflow_usd Decimal(24, 8) CODEC(ZSTD(3)),
    netflow_signal String CODEC(ZSTD(3)),
    whale_count UInt64 CODEC(T64, ZSTD(3)),
    transfer_count UInt64 CODEC(T64, ZSTD(3)),
    top_chain String CODEC(ZSTD(3)),
    confidence Decimal(6, 4) CODEC(ZSTD(3)),
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_ads_flow_symbol std_symbol TYPE set(100) GRANULARITY 4,
    INDEX idx_ads_flow_signal netflow_signal TYPE set(10) GRANULARITY 4
) ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMM(window_start)
ORDER BY (std_symbol, window_start)
TTL window_start + INTERVAL 365 DAY;

-- ============================================================================
-- Cognition Layer: Evidence Graph + LLM Audit (Phase 1)
-- ============================================================================

CREATE TABLE IF NOT EXISTS cog_evidence_nodes (
    graph_id String CODEC(ZSTD(3)),
    node_id String CODEC(ZSTD(3)),
    node_type LowCardinality(String),
    payload String CODEC(ZSTD(3)),
    relevance_score Float32 CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_node_type node_type TYPE set(20) GRANULARITY 4
) ENGINE = MergeTree
PARTITION BY toYYYYMM(created_at)
ORDER BY (graph_id, node_type, node_id)
TTL created_at + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS cog_evidence_edges (
    graph_id String CODEC(ZSTD(3)),
    src_node_id String CODEC(ZSTD(3)),
    dst_node_id String CODEC(ZSTD(3)),
    edge_type LowCardinality(String),
    weight Float32 CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_edge_type edge_type TYPE set(10) GRANULARITY 4
) ENGINE = MergeTree
PARTITION BY toYYYYMM(created_at)
ORDER BY (graph_id, src_node_id, dst_node_id)
TTL created_at + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS cog_llm_call_log (
    correlation_id String CODEC(ZSTD(3)),
    purpose LowCardinality(String),
    model String CODEC(ZSTD(3)),
    provider LowCardinality(String) DEFAULT '',
    tokens_in UInt32 CODEC(T64, ZSTD(3)),
    tokens_out UInt32 CODEC(T64, ZSTD(3)),
    latency_ms UInt32 CODEC(T64, ZSTD(3)),
    status LowCardinality(String),
    cost_usd Decimal(10, 6) CODEC(ZSTD(3)),
    cached UInt8 DEFAULT 0,
    fallback_used UInt8 DEFAULT 0,
    fallback_reason String DEFAULT '' CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_llm_purpose purpose TYPE set(10) GRANULARITY 4,
    INDEX idx_llm_status status TYPE set(10) GRANULARITY 4
) ENGINE = MergeTree
PARTITION BY toYYYYMM(created_at)
ORDER BY (created_at, correlation_id)
TTL created_at + INTERVAL 365 DAY;

CREATE TABLE IF NOT EXISTS cog_feedback_log (
    alert_id String CODEC(ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    alert_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    read_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    decision_time DateTime CODEC(DoubleDelta, ZSTD(3)),
    decision_action LowCardinality(String),
    decision_latency_ms UInt64 CODEC(T64, ZSTD(3)),
    user_feedback String CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_feedback_action decision_action TYPE set(10) GRANULARITY 4,
    INDEX idx_feedback_symbol symbol TYPE set(50) GRANULARITY 4
) ENGINE = MergeTree
PARTITION BY toYYYYMM(created_at)
ORDER BY (created_at, alert_id)
TTL created_at + INTERVAL 365 DAY;

-- 认知层 KPI 事件埋点表
-- 收集"用户从告警查看 → 决策完成"全生命周期事件，用于 MTTD / 决策率等 KPI 计算
CREATE TABLE IF NOT EXISTS cog_kpi_event (
    event_time DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    event_type LowCardinality(String) CODEC(ZSTD(3)),       -- alert_view / alert_view_duration / alert_action / evidence_drilldown / alert_brief_generated
    alert_id String CODEC(ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    latency_ms Nullable(UInt64) CODEC(T64, ZSTD(3)),         -- alert_view_duration / alert_action 类含
    client_ts Nullable(Int64) CODEC(DoubleDelta, ZSTD(3)),  -- 客户端时钟（毫秒）
    extra_json String DEFAULT '' CODEC(ZSTD(3)),
    event_origin LowCardinality(String) DEFAULT 'UNKNOWN',
    INDEX idx_kpi_type event_type TYPE set(10) GRANULARITY 4,
    INDEX idx_kpi_alert alert_id TYPE bloom_filter(0.01) GRANULARITY 4
) ENGINE = MergeTree
PARTITION BY toYYYYMM(event_time)
ORDER BY (event_time, event_type, alert_id)
TTL toDateTime(event_time) + INTERVAL 180 DAY;

ALTER TABLE cog_kpi_event
    ADD COLUMN IF NOT EXISTS event_origin LowCardinality(String) DEFAULT 'UNKNOWN';

-- 决策建议级 trace read model
-- 从既有 KPI 事件中标准化建议、反馈和证据交互锚点，供后续 outcome/反馈对账复用。
-- 这些 read model 会随既定口径演进：启动时以 CREATE OR REPLACE VIEW 原地替换定义，避免旧 volume 保留过期 SQL，
-- 也不会像先 DROP 再 CREATE 那样在重启期间短暂缺失（C-12）。

CREATE OR REPLACE VIEW ads_decision_trace_event AS
SELECT
    event_time,
    event_type,
    multiIf(
        JSONExtractString(extra_json, 'decisionTraceId') != '',
        JSONExtractString(extra_json, 'decisionTraceId'),
        JSONExtractString(extra_json, 'traceId') != '',
        JSONExtractString(extra_json, 'traceId'),
        alert_id != '',
        concat('alert:', alert_id),
        ''
    ) AS decision_trace_id,
    multiIf(
        event_type IN ('agent_chat_response', 'agent_chat_feedback'),
        'AGENT_CHAT',
        event_type = 'paper_trading_signal',
        'PAPER_TRADING',
        event_type IN ('alert_action', 'alert_view_duration', 'evidence_drilldown', 'alert_brief_generated'),
        'ALERT_WHY',
        'UNKNOWN'
    ) AS decision_source,
    multiIf(
        event_type IN ('agent_chat_response', 'paper_trading_signal', 'alert_brief_generated'),
        'SUGGESTION',
        event_type = 'agent_chat_feedback',
        'FEEDBACK',
        event_type = 'alert_action' AND (
            JSONExtractString(extra_json, 'verdict') != ''
            OR JSONExtractString(extra_json, 'feedback') != ''
        ),
        'FEEDBACK',
        event_type IN ('alert_view_duration', 'evidence_drilldown', 'alert_action'),
        'EVIDENCE_INTERACTION',
        'UNKNOWN'
    ) AS event_role,
    alert_id,
    symbol,
    if(
        JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0,
        JSONExtractInt(extra_json, 'decisionTriggerTimestamp'),
        ifNull(client_ts, toUnixTimestamp64Milli(event_time))
    ) AS decision_trigger_ts_ms,
    multiIf(
        JSONExtractString(extra_json, 'feedback') != '',
        JSONExtractString(extra_json, 'feedback'),
        JSONExtractString(extra_json, 'verdict') != '',
        JSONExtractString(extra_json, 'verdict'),
        ''
    ) AS feedback_action,
    multiIf(
        JSONExtractString(extra_json, 'outcomeMode') != '',
        JSONExtractString(extra_json, 'outcomeMode'),
        JSONHas(extra_json, 'outcomeHorizonMinutes')
            OR JSONHas(extra_json, 'outcomeReturnBps')
            OR JSONHas(extra_json, 'outcomeAlignedReturnBps')
            OR JSONHas(extra_json, 'outcomeMaxAdverseExcursionBps'),
        'FIXED_HORIZON',
        JSONHas(extra_json, 'resultTotalReturnPct'),
        'CUMULATIVE_SNAPSHOT',
        ''
    ) AS outcome_mode,
    multiIf(
        JSONExtractString(extra_json, 'riskMetricType') != '',
        JSONExtractString(extra_json, 'riskMetricType'),
        JSONHas(extra_json, 'outcomeMaxAdverseExcursionBps'),
        'MAX_ADVERSE_EXCURSION',
        JSONHas(extra_json, 'resultMaxDrawdownPct'),
        'SNAPSHOT_MAX_DRAWDOWN',
        ''
    ) AS risk_metric_type,
    multiIf(
        JSONExtractString(extra_json, 'outcomeProvenance') != '',
        JSONExtractString(extra_json, 'outcomeProvenance'),
        JSONExtractString(extra_json, 'provenance') != '',
        JSONExtractString(extra_json, 'provenance'),
        event_type = 'paper_trading_signal',
        'SYNTHETIC',
        ''
    ) AS outcome_provenance,
    multiIf(
        JSONHas(extra_json, 'advisoryOnly'),
        JSONExtractBool(extra_json, 'advisoryOnly'),
        JSONHas(extra_json, 'isAdvisoryOnly'),
        JSONExtractBool(extra_json, 'isAdvisoryOnly'),
        event_type IN ('paper_trading_signal', 'alert_brief_generated'),
        1,
        0
    ) AS advisory_only,
    JSONExtractString(extra_json, 'accountId') AS account_id,
    JSONExtractString(extra_json, 'feedMode') AS feed_mode,
    JSONExtractString(extra_json, 'dataSource') AS data_source,
    if(JSONHas(extra_json, 'dataFreshnessMs'), JSONExtractInt(extra_json, 'dataFreshnessMs'), NULL) AS data_freshness_ms,
    if(JSONHas(extra_json, 'lastBarTimestamp'), JSONExtractInt(extra_json, 'lastBarTimestamp'), NULL) AS last_bar_ts_ms,
    JSONExtractString(extra_json, 'signal') AS signal,
    JSONExtractString(extra_json, 'signalSource') AS signal_source,
    JSONExtractString(extra_json, 'strategyType') AS strategy_type,
    JSONExtractString(extra_json, 'interval') AS timeframe,
    if(JSONHas(extra_json, 'resultTotalReturnPct'), JSONExtractFloat(extra_json, 'resultTotalReturnPct'), NULL) AS outcome_return_pct,
    if(JSONHas(extra_json, 'resultMaxDrawdownPct'), JSONExtractFloat(extra_json, 'resultMaxDrawdownPct'), NULL) AS outcome_max_drawdown_pct,
    if(JSONHas(extra_json, 'resultWinRatePct'), JSONExtractFloat(extra_json, 'resultWinRatePct'), NULL) AS outcome_win_rate_pct,
    if(JSONHas(extra_json, 'resultTotalTrades'), JSONExtractInt(extra_json, 'resultTotalTrades'), NULL) AS outcome_trade_count,
    if(JSONHas(extra_json, 'resultFinalCapital'), JSONExtractFloat(extra_json, 'resultFinalCapital'), NULL) AS outcome_final_capital,
    if(JSONHas(extra_json, 'outcomeHorizonMinutes'), JSONExtractInt(extra_json, 'outcomeHorizonMinutes'), NULL) AS outcome_horizon_minutes,
    if(JSONHas(extra_json, 'outcomeReturnBps'), JSONExtractFloat(extra_json, 'outcomeReturnBps'), NULL) AS outcome_return_bps,
    if(JSONHas(extra_json, 'outcomeAlignedReturnBps'), JSONExtractFloat(extra_json, 'outcomeAlignedReturnBps'), NULL) AS outcome_aligned_return_bps,
    if(JSONHas(extra_json, 'outcomeMaxAdverseExcursionBps'), JSONExtractFloat(extra_json, 'outcomeMaxAdverseExcursionBps'), NULL) AS outcome_max_adverse_excursion_bps,
    JSONExtractString(extra_json, 'outcomeLabel') AS outcome_label,
    if(JSONHas(extra_json, 'outcomeEvaluatedAt'), JSONExtractInt(extra_json, 'outcomeEvaluatedAt'), NULL) AS outcome_evaluated_at_ms
FROM cog_kpi_event
WHERE (event_origin = 'SERVER' AND event_type IN (
    'agent_chat_response', 'paper_trading_signal', 'alert_brief_generated'
))
OR (event_origin = 'CLIENT' AND event_type IN (
    'agent_chat_feedback', 'alert_action', 'alert_view_duration', 'evidence_drilldown'
))
UNION ALL
SELECT
    model_signal.ts AS event_time,
    'model_signal' AS event_type,
    concat(
        'model:',
        model_signal.std_symbol,
        ':',
        model_signal.timeframe,
        ':',
        model_signal.model_name,
        ':',
        toString(toUnixTimestamp(model_signal.ts))
    ) AS decision_trace_id,
    'MODEL_SIGNAL' AS decision_source,
    'SUGGESTION' AS event_role,
    '' AS alert_id,
    model_signal.std_symbol AS symbol,
    toInt64(toUnixTimestamp(model_signal.ts) * 1000) AS decision_trigger_ts_ms,
    '' AS feedback_action,
    '' AS outcome_mode,
    '' AS risk_metric_type,
    '' AS outcome_provenance,
    1 AS advisory_only,
    '' AS account_id,
    '' AS feed_mode,
    '' AS data_source,
    CAST(NULL, 'Nullable(Int64)') AS data_freshness_ms,
    CAST(NULL, 'Nullable(Int64)') AS last_bar_ts_ms,
    model_signal.signal AS signal,
    model_signal.model_name AS signal_source,
    'MODEL_SIGNAL' AS strategy_type,
    model_signal.timeframe AS timeframe,
    CAST(NULL, 'Nullable(Float64)') AS outcome_return_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_max_drawdown_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_win_rate_pct,
    CAST(NULL, 'Nullable(Int64)') AS outcome_trade_count,
    CAST(NULL, 'Nullable(Float64)') AS outcome_final_capital,
    CAST(NULL, 'Nullable(Int64)') AS outcome_horizon_minutes,
    CAST(NULL, 'Nullable(Float64)') AS outcome_return_bps,
    CAST(NULL, 'Nullable(Float64)') AS outcome_aligned_return_bps,
    CAST(NULL, 'Nullable(Float64)') AS outcome_max_adverse_excursion_bps,
    '' AS outcome_label,
    CAST(NULL, 'Nullable(Int64)') AS outcome_evaluated_at_ms
FROM ads_model_signal_1m model_signal
UNION ALL
SELECT
    model_outcome.evaluated_at AS event_time,
    'model_signal_outcome' AS event_type,
    concat(
        'model:',
        model_outcome.std_symbol,
        ':',
        model_outcome.timeframe,
        ':',
        model_outcome.model_name,
        ':',
        toString(toUnixTimestamp(model_outcome.signal_ts))
    ) AS decision_trace_id,
    'MODEL_SIGNAL' AS decision_source,
    'OUTCOME' AS event_role,
    '' AS alert_id,
    model_outcome.std_symbol AS symbol,
    toInt64(toUnixTimestamp(model_outcome.signal_ts) * 1000) AS decision_trigger_ts_ms,
    '' AS feedback_action,
    'FIXED_HORIZON' AS outcome_mode,
    'MAX_ADVERSE_EXCURSION' AS risk_metric_type,
    'DERIVED' AS outcome_provenance,
    1 AS advisory_only,
    '' AS account_id,
    '' AS feed_mode,
    '' AS data_source,
    CAST(NULL, 'Nullable(Int64)') AS data_freshness_ms,
    CAST(NULL, 'Nullable(Int64)') AS last_bar_ts_ms,
    model_outcome.signal AS signal,
    model_outcome.model_name AS signal_source,
    'MODEL_SIGNAL' AS strategy_type,
    model_outcome.timeframe AS timeframe,
    CAST(NULL, 'Nullable(Float64)') AS outcome_return_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_max_drawdown_pct,
    CAST(NULL, 'Nullable(Float64)') AS outcome_win_rate_pct,
    CAST(NULL, 'Nullable(Int64)') AS outcome_trade_count,
    CAST(NULL, 'Nullable(Float64)') AS outcome_final_capital,
    toInt64(model_outcome.horizon_minutes) AS outcome_horizon_minutes,
    toFloat64(model_outcome.return_bps) AS outcome_return_bps,
    toFloat64(model_outcome.aligned_return_bps) AS outcome_aligned_return_bps,
    toFloat64(model_outcome.max_adverse_excursion_bps) AS outcome_max_adverse_excursion_bps,
    model_outcome.outcome AS outcome_label,
    toInt64(toUnixTimestamp(model_outcome.evaluated_at) * 1000) AS outcome_evaluated_at_ms
FROM ads_signal_outcome_eval_1m model_outcome;

-- Paper Trading 建议级 1m fixed-horizon outcome read model
-- 只读 replay：从建议触发 Bar 与下一根 1m Kline 计算收益、方向对齐收益与 MAE；不写回 KPI，不执行交易。
CREATE OR REPLACE VIEW ads_paper_trading_fixed_horizon_outcome_1m AS
SELECT
    base.decision_trace_id,
    base.symbol,
    base.account_id,
    base.feed_mode,
    base.signal,
    base.signal_source,
    base.strategy_type,
    base.timeframe,
    base.horizon_minutes,
    base.decision_trigger_ts_ms,
    base.entry_time,
    base.exit_time,
    base.entry_price,
    base.exit_price,
    base.return_bps,
    multiIf(
        base.signal = 'BUY',
        base.return_bps,
        base.signal = 'SELL',
        -base.return_bps,
        base.signal = 'HOLD',
        -abs(base.return_bps),
        0.0
    ) AS aligned_return_bps,
    multiIf(
        base.signal = 'BUY',
        round(greatest(base.entry_price - base.path_low, 0.0) / base.entry_price * 10000, 4),
        base.signal = 'SELL',
        round(greatest(base.path_high - base.entry_price, 0.0) / base.entry_price * 10000, 4),
        base.signal = 'HOLD',
        round(greatest(abs(base.path_high - base.entry_price), abs(base.entry_price - base.path_low)) / base.entry_price * 10000, 4),
        0.0
    ) AS max_adverse_excursion_bps,
    multiIf(
        base.signal = 'BUY' AND base.return_bps > 0,
        'HIT',
        base.signal = 'BUY' AND base.return_bps < 0,
        'MISS',
        base.signal = 'SELL' AND base.return_bps < 0,
        'HIT',
        base.signal = 'SELL' AND base.return_bps > 0,
        'MISS',
        base.signal = 'HOLD' AND base.return_bps = 0,
        'HIT',
        base.signal = 'HOLD',
        'MISS',
        'NEUTRAL'
    ) AS outcome_label,
    'FIXED_HORIZON' AS outcome_mode,
    'MAX_ADVERSE_EXCURSION' AS risk_metric_type,
    'DERIVED' AS outcome_provenance,
    base.exit_time + INTERVAL 1 MINUTE AS evaluated_at
FROM (
    SELECT
        signal.decision_trace_id,
        signal.symbol,
        signal.account_id,
        signal.feed_mode,
        signal.signal,
        signal.signal_source,
        signal.strategy_type,
        signal.timeframe,
        1 AS horizon_minutes,
        signal.decision_trigger_ts_ms,
        entry.open_time AS entry_time,
        exit.open_time AS exit_time,
        toFloat64(entry.close) AS entry_price,
        toFloat64(exit.close) AS exit_price,
        least(toFloat64(entry.low), toFloat64(exit.low)) AS path_low,
        greatest(toFloat64(entry.high), toFloat64(exit.high)) AS path_high,
        round((toFloat64(exit.close) - toFloat64(entry.close)) / toFloat64(entry.close) * 10000, 4) AS return_bps
    FROM ads_decision_trace_event signal
    INNER JOIN dws_kline_1m entry
        ON entry.std_symbol = signal.symbol
        AND entry.open_time = toDateTime(intDiv(signal.last_bar_ts_ms, 1000))
    INNER JOIN dws_kline_1m exit
        ON exit.std_symbol = signal.symbol
        AND exit.open_time = entry.open_time + INTERVAL 1 MINUTE
    WHERE signal.decision_source = 'PAPER_TRADING'
      AND signal.event_role = 'SUGGESTION'
      AND signal.feed_mode = 'REALTIME'
      AND signal.data_source = 'REALTIME_KLINE'
      AND signal.last_bar_ts_ms IS NOT NULL
      AND modulo(signal.last_bar_ts_ms, 60000) = 0
      AND signal.timeframe = '1m'
      AND signal.signal IN ('BUY', 'SELL', 'HOLD')
      AND entry.close > 0
      AND exit.close > 0
) base;

-- 决策建议级质量 fact read model
-- 一条 decision_trace_id 汇总建议、反馈、证据交互与 outcome 锚点状态；不计算新的金融结果。
CREATE OR REPLACE VIEW ads_decision_quality_fact AS
SELECT
    decision_trace_id,
    argMaxIf(source_decision_source, tuple(event_time, source_decision_trigger_ts_ms), source_decision_source != '') AS decision_source,
    argMaxIf(source_symbol, tuple(event_time, source_decision_trigger_ts_ms), source_symbol != '') AS symbol,
    argMaxIf(source_alert_id, tuple(event_time, source_decision_trigger_ts_ms), source_alert_id != '') AS alert_id,
    min(event_time) AS first_event_time,
    max(event_time) AS last_event_time,
    min(source_decision_trigger_ts_ms) AS decision_trigger_ts_ms,
    countIf(source_event_role = 'SUGGESTION') AS suggestion_event_count,
    countIf(source_event_role = 'FEEDBACK') AS feedback_event_count,
    countIf(source_event_role = 'EVIDENCE_INTERACTION') AS evidence_interaction_count,
    countIf(source_event_role = 'SUGGESTION') > 0 AS has_suggestion,
    countIf(source_event_role = 'FEEDBACK') > 0 AS has_feedback,
    countIf(source_event_role = 'EVIDENCE_INTERACTION') > 0 AS has_evidence_interaction,
    countIf(source_outcome_mode != '') > 0 AS has_outcome,
    argMaxIf(source_feedback_action, tuple(event_time, source_decision_trigger_ts_ms), source_feedback_action != '') AS feedback_action,
    argMaxIf(source_outcome_mode, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_mode != '') AS outcome_mode,
    argMaxIf(source_risk_metric_type, tuple(event_time, source_decision_trigger_ts_ms), source_risk_metric_type != '') AS risk_metric_type,
    argMaxIf(source_outcome_provenance, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_provenance != '') AS outcome_provenance,
    countIf(source_event_role = 'SUGGESTION') > 0
        AND countIf(source_event_role = 'SUGGESTION' AND source_advisory_only = 0) = 0 AS advisory_only,
    argMaxIf(source_account_id, tuple(event_time, source_decision_trigger_ts_ms), source_account_id != '') AS account_id,
    argMaxIf(source_feed_mode, tuple(event_time, source_decision_trigger_ts_ms), source_feed_mode != '') AS feed_mode,
    argMaxIf(source_data_source, tuple(event_time, source_decision_trigger_ts_ms), source_data_source != '') AS data_source,
    argMaxIf(source_data_freshness_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_data_freshness_ms)) AS data_freshness_ms,
    argMaxIf(source_last_bar_ts_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_last_bar_ts_ms)) AS last_bar_ts_ms,
    argMaxIf(source_signal, tuple(event_time, source_decision_trigger_ts_ms), source_signal != '') AS signal,
    argMaxIf(source_signal_source, tuple(event_time, source_decision_trigger_ts_ms), source_signal_source != '') AS signal_source,
    argMaxIf(source_strategy_type, tuple(event_time, source_decision_trigger_ts_ms), source_strategy_type != '') AS strategy_type,
    argMaxIf(source_timeframe, tuple(event_time, source_decision_trigger_ts_ms), source_timeframe != '') AS timeframe,
    argMaxIf(source_outcome_return_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_return_pct)) AS outcome_return_pct,
    argMaxIf(source_outcome_max_drawdown_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_max_drawdown_pct)) AS outcome_max_drawdown_pct,
    argMaxIf(source_outcome_win_rate_pct, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_win_rate_pct)) AS outcome_win_rate_pct,
    argMaxIf(source_outcome_trade_count, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_trade_count)) AS outcome_trade_count,
    argMaxIf(source_outcome_final_capital, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_final_capital)) AS outcome_final_capital,
    argMaxIf(source_outcome_horizon_minutes, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_horizon_minutes)) AS outcome_horizon_minutes,
    argMaxIf(source_outcome_return_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_return_bps)) AS outcome_return_bps,
    argMaxIf(source_outcome_aligned_return_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_aligned_return_bps)) AS outcome_aligned_return_bps,
    argMaxIf(source_outcome_max_adverse_excursion_bps, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_max_adverse_excursion_bps)) AS outcome_max_adverse_excursion_bps,
    argMaxIf(source_outcome_label, tuple(event_time, source_decision_trigger_ts_ms), source_outcome_label != '') AS outcome_label,
    argMaxIf(source_outcome_evaluated_at_ms, tuple(event_time, source_decision_trigger_ts_ms), isNotNull(source_outcome_evaluated_at_ms)) AS outcome_evaluated_at_ms
FROM (
    SELECT
        event_time,
        event_type,
        decision_trace_id,
        decision_source AS source_decision_source,
        event_role AS source_event_role,
        alert_id AS source_alert_id,
        symbol AS source_symbol,
        decision_trigger_ts_ms AS source_decision_trigger_ts_ms,
        feedback_action AS source_feedback_action,
        outcome_mode AS source_outcome_mode,
        risk_metric_type AS source_risk_metric_type,
        outcome_provenance AS source_outcome_provenance,
        advisory_only AS source_advisory_only,
        account_id AS source_account_id,
        feed_mode AS source_feed_mode,
        data_source AS source_data_source,
        data_freshness_ms AS source_data_freshness_ms,
        last_bar_ts_ms AS source_last_bar_ts_ms,
        signal AS source_signal,
        signal_source AS source_signal_source,
        strategy_type AS source_strategy_type,
        timeframe AS source_timeframe,
        outcome_return_pct AS source_outcome_return_pct,
        outcome_max_drawdown_pct AS source_outcome_max_drawdown_pct,
        outcome_win_rate_pct AS source_outcome_win_rate_pct,
        outcome_trade_count AS source_outcome_trade_count,
        outcome_final_capital AS source_outcome_final_capital,
        outcome_horizon_minutes AS source_outcome_horizon_minutes,
        outcome_return_bps AS source_outcome_return_bps,
        outcome_aligned_return_bps AS source_outcome_aligned_return_bps,
        outcome_max_adverse_excursion_bps AS source_outcome_max_adverse_excursion_bps,
        outcome_label AS source_outcome_label,
        outcome_evaluated_at_ms AS source_outcome_evaluated_at_ms
    FROM ads_decision_trace_event
    UNION ALL
    SELECT
        evaluated_at AS event_time,
        'paper_trading_fixed_horizon_outcome' AS event_type,
        decision_trace_id,
        'PAPER_TRADING' AS decision_source,
        'OUTCOME' AS event_role,
        '' AS alert_id,
        symbol,
        decision_trigger_ts_ms AS source_decision_trigger_ts_ms,
        '' AS feedback_action,
        outcome_mode,
        risk_metric_type,
        outcome_provenance,
        1 AS advisory_only,
        account_id,
        feed_mode,
        '' AS data_source,
        CAST(NULL, 'Nullable(Int64)') AS data_freshness_ms,
        CAST(NULL, 'Nullable(Int64)') AS last_bar_ts_ms,
        signal,
        signal_source,
        strategy_type,
        timeframe,
        CAST(NULL, 'Nullable(Float64)') AS outcome_return_pct,
        CAST(NULL, 'Nullable(Float64)') AS outcome_max_drawdown_pct,
        CAST(NULL, 'Nullable(Float64)') AS outcome_win_rate_pct,
        CAST(NULL, 'Nullable(Int64)') AS outcome_trade_count,
        CAST(NULL, 'Nullable(Float64)') AS outcome_final_capital,
        toInt64(horizon_minutes) AS outcome_horizon_minutes,
        return_bps AS outcome_return_bps,
        aligned_return_bps AS outcome_aligned_return_bps,
        max_adverse_excursion_bps AS outcome_max_adverse_excursion_bps,
        outcome_label,
        toInt64(toUnixTimestamp(evaluated_at) * 1000) AS outcome_evaluated_at_ms
    FROM ads_paper_trading_fixed_horizon_outcome_1m
) decision_events
WHERE decision_trace_id != ''
GROUP BY decision_trace_id;

-- 固定 horizon 决策质量事实
-- 与兼容视图 ads_decision_quality_fact 分离：后者每个 trace 只保留最新 outcome，不能用于跨 horizon 比较。
-- 本视图保持一条 decision_trace_id + outcome_horizon_minutes 一行，并复用建议级元数据。
CREATE OR REPLACE VIEW ads_decision_quality_horizon_fact AS
SELECT
    base.decision_trace_id,
    base.decision_source,
    base.symbol,
    base.decision_trigger_ts_ms,
    base.account_id,
    base.feed_mode,
    base.signal,
    base.signal_source,
    base.strategy_type,
    base.timeframe,
    outcome.outcome_horizon_minutes AS outcome_horizon_minutes,
    outcome.outcome_return_bps AS outcome_return_bps,
    outcome.outcome_aligned_return_bps AS outcome_aligned_return_bps,
    outcome.outcome_max_adverse_excursion_bps AS outcome_max_adverse_excursion_bps,
    outcome.outcome_label AS outcome_label,
    outcome.outcome_mode AS outcome_mode,
    outcome.risk_metric_type AS risk_metric_type,
    outcome.outcome_provenance AS outcome_provenance,
    outcome.outcome_evaluated_at_ms AS outcome_evaluated_at_ms
FROM ads_decision_quality_fact base
INNER JOIN (
    SELECT
        decision_trace_id,
        toUInt16(source_outcome_horizon_minutes) AS outcome_horizon_minutes,
        argMaxIf(source_outcome_return_bps, tuple(event_time, source_outcome_evaluated_at_ms),
            isNotNull(source_outcome_return_bps)) AS outcome_return_bps,
        argMaxIf(source_outcome_aligned_return_bps, tuple(event_time, source_outcome_evaluated_at_ms),
            isNotNull(source_outcome_aligned_return_bps)) AS outcome_aligned_return_bps,
        argMaxIf(source_outcome_max_adverse_excursion_bps, tuple(event_time, source_outcome_evaluated_at_ms),
            isNotNull(source_outcome_max_adverse_excursion_bps)) AS outcome_max_adverse_excursion_bps,
        argMaxIf(source_outcome_label, tuple(event_time, source_outcome_evaluated_at_ms),
            source_outcome_label != '') AS outcome_label,
        argMaxIf(source_outcome_mode, tuple(event_time, source_outcome_evaluated_at_ms),
            source_outcome_mode != '') AS outcome_mode,
        argMaxIf(source_risk_metric_type, tuple(event_time, source_outcome_evaluated_at_ms),
            source_risk_metric_type != '') AS risk_metric_type,
        argMaxIf(source_outcome_provenance, tuple(event_time, source_outcome_evaluated_at_ms),
            source_outcome_provenance != '') AS outcome_provenance,
        max(source_outcome_evaluated_at_ms) AS outcome_evaluated_at_ms
    FROM (
        SELECT
            event_time,
            decision_trace_id,
            outcome_horizon_minutes AS source_outcome_horizon_minutes,
            outcome_return_bps AS source_outcome_return_bps,
            outcome_aligned_return_bps AS source_outcome_aligned_return_bps,
            outcome_max_adverse_excursion_bps AS source_outcome_max_adverse_excursion_bps,
            outcome_label AS source_outcome_label,
            outcome_mode AS source_outcome_mode,
            risk_metric_type AS source_risk_metric_type,
            outcome_provenance AS source_outcome_provenance,
            coalesce(outcome_evaluated_at_ms, toInt64(0)) AS source_outcome_evaluated_at_ms
        FROM ads_decision_trace_event
        WHERE event_role = 'OUTCOME'
          AND isNotNull(outcome_horizon_minutes)
          AND outcome_horizon_minutes > 0
        UNION ALL
        SELECT
            evaluated_at AS event_time,
            decision_trace_id,
            toInt64(horizon_minutes) AS source_outcome_horizon_minutes,
            return_bps AS source_outcome_return_bps,
            aligned_return_bps AS source_outcome_aligned_return_bps,
            max_adverse_excursion_bps AS source_outcome_max_adverse_excursion_bps,
            outcome_label AS source_outcome_label,
            outcome_mode AS source_outcome_mode,
            risk_metric_type AS source_risk_metric_type,
            outcome_provenance AS source_outcome_provenance,
            -- evaluated_at is DateTime in this view under ClickHouse 24.11; the
            -- DateTime64-only helper rejects it. Keep the established second-to-ms
            -- conversion used by the sibling decision-quality view above.
            toInt64(toUnixTimestamp(evaluated_at) * 1000) AS source_outcome_evaluated_at_ms
        FROM ads_paper_trading_fixed_horizon_outcome_1m
        WHERE horizon_minutes > 0
    ) horizon_events
    WHERE decision_trace_id != ''
    GROUP BY decision_trace_id, source_outcome_horizon_minutes
) outcome ON outcome.decision_trace_id = base.decision_trace_id
WHERE base.has_suggestion;

CREATE TABLE IF NOT EXISTS ads_dq_diagnosis (
    event_time DateTime64(3) CODEC(DoubleDelta, ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    source String CODEC(ZSTD(3)),
    cause Enum8('clock_skew'=1, 'format_drift'=2, 'seq_gap'=3, 'cross_disagree'=4, 'latency_spike'=5, 'invalid_payload'=6, 'low_dq_score'=7, 'unknown'=99) CODEC(ZSTD(3)),
    confidence Float32 CODEC(ZSTD(3)),
    suggested_action String CODEC(ZSTD(3)),
    evidence_refs Array(String) CODEC(ZSTD(3)),
    auto_executed Bool CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(created_at)
ORDER BY (event_time, symbol, source)
TTL created_at + INTERVAL 90 DAY;

CREATE TABLE IF NOT EXISTS ads_dq_suspect_events (
    event_id String CODEC(ZSTD(3)),
    timestamp DateTime CODEC(DoubleDelta, ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    suspect_source String CODEC(ZSTD(3)),
    source_median Decimal(18, 8) CODEC(ZSTD(3)),
    consensus_median Decimal(18, 8) CODEC(ZSTD(3)),
    deviation Decimal(18, 8) CODEC(ZSTD(3)),
    stddev Decimal(18, 8) CODEC(ZSTD(3)),
    deviation_sigma Decimal(10, 4) CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(created_at)
PARTITION BY toYYYYMM(timestamp)
ORDER BY (symbol, timestamp, suspect_source, event_id)
TTL timestamp + INTERVAL 90 DAY;
