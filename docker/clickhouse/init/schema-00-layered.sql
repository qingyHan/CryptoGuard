-- CryptoGuard 当前 ClickHouse 模式。初始化脚本调用方负责选定空库。
-- 表定义先于视图，以当前事件版本、租户范围与发布时点合同为准。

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
    source_times Array(Int64) CODEC(ZSTD(3)),
    source_revisions Array(UInt64) CODEC(ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    CONSTRAINT complete_source CHECK version > 0 AND length(source_times) > 0 AND length(source_times) = length(source_revisions)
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
    source_times Array(Int64) CODEC(ZSTD(3)),
    source_revisions Array(UInt64) CODEC(ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    CONSTRAINT complete_source CHECK version > 0 AND length(source_times) > 0 AND length(source_times) = length(source_revisions)
) ENGINE = MergeTree()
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
    source_times Array(Int64) CODEC(ZSTD(3)),
    source_revisions Array(UInt64) CODEC(ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    CONSTRAINT complete_source CHECK version > 0 AND length(source_times) > 0 AND length(source_times) = length(source_revisions)
) ENGINE = MergeTree()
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
    source_times Array(Int64) CODEC(ZSTD(3)),
    source_revisions Array(UInt64) CODEC(ZSTD(3)),
    version UInt64 CODEC(T64, ZSTD(3)),
    updated_at DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    CONSTRAINT complete_source CHECK version > 0 AND length(source_times) > 0 AND length(source_times) = length(source_revisions)
) ENGINE = MergeTree()
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 730 DAY;

CREATE TABLE IF NOT EXISTS ads_feature_snapshot_1m (
    std_symbol String CODEC(ZSTD(3)),
    timeframe String CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3)),
    rsi Decimal(10, 4) CODEC(ZSTD(3)),
    macd Decimal(18, 6) CODEC(ZSTD(3)),
    vol Decimal(28, 8) CODEC(ZSTD(3)),
    macd_ratio Decimal(38, 10) CODEC(ZSTD(3)),
    realized_volatility_20 Decimal(38, 10) CODEC(ZSTD(3)),
    trend String CODEC(ZSTD(3)),
    feature_version String CODEC(ZSTD(3)),
    source_window_start DateTime CODEC(DoubleDelta, ZSTD(3)),
    source_window_end DateTime CODEC(DoubleDelta, ZSTD(3)),
    lookback_bars UInt16 CODEC(T64, ZSTD(3)),
    feature_set_hash String CODEC(ZSTD(3)),
    closed_at DateTime64(3, 'UTC') CODEC(DoubleDelta, ZSTD(3)),
    available_at DateTime64(3, 'UTC') CODEC(DoubleDelta, ZSTD(3)),
    feature_spec_digest String CODEC(ZSTD(3)),
    source_revisions Array(UInt64) CODEC(ZSTD(3)),
    fact_id FixedString(64),
    updated_at DateTime64(3, 'UTC') DEFAULT now64(3, 'UTC') CODEC(DoubleDelta, ZSTD(3)),
    INDEX idx_rsi rsi TYPE minmax GRANULARITY 4,
    INDEX idx_trend trend TYPE set(10) GRANULARITY 4,
    INDEX idx_timeframe timeframe TYPE set(10) GRANULARITY 4,
    INDEX idx_feature_version feature_version TYPE set(20) GRANULARITY 4,
    CONSTRAINT complete_feature CHECK lookback_bars > 0 AND length(source_revisions) = lookback_bars AND arrayAll(revision -> revision > 0, source_revisions) AND notEmpty(feature_set_hash) AND notEmpty(feature_spec_digest) AND available_at >= closed_at AND match(fact_id, '^[0-9a-f]{64}$')
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, timeframe, ts, feature_version, fact_id)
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
    updated_at DateTime DEFAULT now(),
    decision_id String,
    decision_context_hash String,
    decision_context_json String CODEC(ZSTD(3)),
    decided_at DateTime64(3, 'UTC') DEFAULT ts,
    evaluation_ts DateTime('UTC') DEFAULT ts,
    snapshot_digest String,
    input_json String CODEC(ZSTD(3)),
    active_path UInt8,
    gate_status String,
    gate_action String,
    recommendation_status String,
    publication_required UInt8 DEFAULT 0
)
ENGINE = ReplacingMergeTree(updated_at)
PARTITION BY toYYYYMMDD(ts)
PRIMARY KEY (std_symbol, timeframe, ts, model_name, model_version, feature_version)
ORDER BY (std_symbol, timeframe, ts, model_name, model_version, feature_version, decision_id)
TTL ts + toIntervalDay(180)
SETTINGS index_granularity = 8192;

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
    model_version String,
    feature_version String,
    decision_id String,
    decided_at DateTime64(3, 'UTC') DEFAULT signal_ts,
    evaluation_ts DateTime('UTC') DEFAULT signal_ts,
    INDEX idx_model model_name TYPE set(20) GRANULARITY 4,
    INDEX idx_outcome outcome TYPE set(10) GRANULARITY 4
)
ENGINE = ReplacingMergeTree(evaluated_at)
PARTITION BY toYYYYMMDD(signal_ts)
PRIMARY KEY (std_symbol, timeframe, model_name, signal_ts, horizon_minutes)
ORDER BY (std_symbol, timeframe, model_name, signal_ts, horizon_minutes, model_version, feature_version, decision_id)
TTL signal_ts + toIntervalDay(180)
SETTINGS index_granularity = 8192;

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
)
ENGINE = ReplacingMergeTree(quarantined_at)
PARTITION BY toYYYYMMDD(quarantined_at)
ORDER BY (std_symbol, event_time, reason_code, cityHash64(raw_event_json))
TTL quarantined_at + toIntervalDay(90)
SETTINGS index_granularity = 8192;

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
)
ENGINE = MergeTree
PARTITION BY toYYYYMM(created_at)
ORDER BY (created_at, correlation_id)
TTL created_at + toIntervalDay(365)
SETTINGS index_granularity = 8192;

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
    tenant_id UInt64 DEFAULT 0,
    INDEX idx_feedback_action decision_action TYPE set(10) GRANULARITY 4,
    INDEX idx_feedback_symbol symbol TYPE set(50) GRANULARITY 4
)
ENGINE = MergeTree
PARTITION BY toYYYYMM(created_at)
ORDER BY (created_at, alert_id)
TTL created_at + toIntervalDay(365)
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS cog_kpi_event (
    event_time DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    event_type LowCardinality(String) CODEC(ZSTD(3)),
    alert_id String CODEC(ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    latency_ms Nullable(UInt64) CODEC(T64, ZSTD(3)),
    client_ts Nullable(Int64) CODEC(DoubleDelta, ZSTD(3)),
    extra_json String DEFAULT '' CODEC(ZSTD(3)),
    event_origin LowCardinality(String) DEFAULT 'UNKNOWN',
    tenant_id UInt64 DEFAULT 0,
    INDEX idx_kpi_type event_type TYPE set(10) GRANULARITY 4,
    INDEX idx_kpi_alert alert_id TYPE bloom_filter(0.01) GRANULARITY 4
)
ENGINE = MergeTree
PARTITION BY toYYYYMM(event_time)
ORDER BY (event_time, event_type, alert_id)
TTL toDateTime(event_time) + toIntervalDay(180)
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS ads_dq_diagnosis (
    event_time DateTime64(3) CODEC(DoubleDelta, ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    source String CODEC(ZSTD(3)),
    cause Nullable(Enum8('clock_skew' = 1, 'format_drift' = 2, 'seq_gap' = 3, 'cross_disagree' = 4, 'latency_spike' = 5, 'invalid_payload' = 6, 'low_dq_score' = 7, 'unknown' = 99)) CODEC(ZSTD(3)),
    confidence Nullable(Float32) CODEC(ZSTD(3)),
    suggested_action Nullable(String) CODEC(ZSTD(3)),
    evidence_refs Array(String) CODEC(ZSTD(3)),
    auto_executed Bool CODEC(ZSTD(3)),
    created_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3)),
    execution_path LowCardinality(String) DEFAULT 'LEGACY_UNVERIFIED',
    degraded_reason String DEFAULT ''
)
ENGINE = ReplacingMergeTree(created_at)
ORDER BY (event_time, symbol, source)
TTL created_at + toIntervalDay(90)
SETTINGS index_granularity = 8192;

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

CREATE TABLE IF NOT EXISTS cog_ops_diagnosis_records (
    event_time DateTime64(3),
    service_name String,
    error_message String,
    stack_trace String,
    cpu_usage Nullable(Float32),
    memory_usage Nullable(Float32),
    jvm_heap_usage Nullable(Float32),
    git_diff_summary String DEFAULT '' COMMENT 'Deprecated: retained for existing table compatibility',
    runtime_evidence String DEFAULT '',
    cause String,
    confidence Float32,
    suggested_action String,
    remediation_steps Array(String),
    created_at DateTime DEFAULT now()
)
ENGINE = ReplacingMergeTree(created_at)
ORDER BY (event_time, service_name)
TTL created_at + toIntervalDay(90)
SETTINGS index_granularity = 8192;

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

CREATE TABLE IF NOT EXISTS tenant_monthly_reports (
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

CREATE TABLE IF NOT EXISTS trade_details (
    event_time DateTime COMMENT '事件时间',
    symbol String COMMENT '交易对',
    trade_id UInt64 COMMENT '交易ID',
    price Decimal(18, 8) COMMENT '成交价格',
    quantity Decimal(18, 8) COMMENT '成交数量',
    amount Decimal(20, 8) COMMENT '成交金额',
    is_buyer_maker UInt8 COMMENT '买方是否挂单方',
    insert_time DateTime DEFAULT now() COMMENT '插入时间'
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (symbol, event_time)
TTL event_time + INTERVAL 30 DAY
SETTINGS index_granularity = 8192,
         min_bytes_for_wide_part = 0,
         min_compress_block_size = 65536,
         max_compress_block_size = 1048576;

CREATE TABLE IF NOT EXISTS kline_data (
    symbol String COMMENT '交易对',
    interval String COMMENT '时间周期: 1m, 5m, 15m, 1h, 1d',
    open_time DateTime COMMENT '开盘时间',
    close_time DateTime COMMENT '收盘时间',
    open Decimal(18, 8) COMMENT '开盘价',
    high Decimal(18, 8) COMMENT '最高价',
    low Decimal(18, 8) COMMENT '最低价',
    close Decimal(18, 8) COMMENT '收盘价',
    volume Decimal(28, 8) COMMENT '成交量',
    quote_volume Decimal(30, 8) COMMENT '成交额',
    trades UInt32 COMMENT '成交笔数',
    version UInt64 COMMENT 'Bound source revision',
    insert_time DateTime DEFAULT now() COMMENT '插入时间',
    INDEX idx_close_time close_time TYPE minmax GRANULARITY 3
)
ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (symbol, interval, open_time)
TTL open_time + toIntervalDay(90)
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS market_stats (
    symbol String COMMENT '交易对',
    stat_time DateTime COMMENT '统计时间',
    time_window String COMMENT '时间窗口: 1h, 24h',
    avg_price Decimal(18, 8) COMMENT '平均价格',
    max_price Decimal(18, 8) COMMENT '最高价',
    min_price Decimal(18, 8) COMMENT '最低价',
    total_volume Decimal(20, 8) COMMENT '总成交量',
    total_amount Decimal(20, 8) COMMENT '总成交额',
    trade_count UInt64 COMMENT '交易笔数',
    volatility Decimal(10, 4) COMMENT '波动率',
    insert_time DateTime DEFAULT now()
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(stat_time)
ORDER BY (symbol, time_window, stat_time)
TTL stat_time + INTERVAL 180 DAY
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS ads_feature_publication (
    fact_id FixedString(64),
    feature_ts DateTime,
    acknowledged_at DateTime64(3, 'UTC') DEFAULT now64(3, 'UTC'),
    CONSTRAINT valid_publication CHECK match(fact_id, '^[0-9a-f]{64}$')
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(feature_ts)
ORDER BY (fact_id, acknowledged_at)
TTL feature_ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS market_data_source_binding (
    pipeline LowCardinality(String),
    topic String,
    topic_id String,
    partitions UInt32,
    contract_version String,
    bound_at DateTime64(3, 'UTC') DEFAULT now64(3, 'UTC'),
    CONSTRAINT valid_binding CHECK partitions > 0 AND notEmpty(topic) AND notEmpty(topic_id) AND notEmpty(contract_version)
) ENGINE = MergeTree()
ORDER BY (pipeline, bound_at);

CREATE TABLE IF NOT EXISTS ads_model_decision_publication (
    std_symbol String,
    decision_id String,
    decision_ts DateTime,
    acknowledged_at DateTime64(6, 'UTC'),
    CONSTRAINT valid_publication CHECK notEmpty(decision_id)
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(decision_ts)
ORDER BY (std_symbol, decision_id, acknowledged_at)
TTL decision_ts + INTERVAL 180 DAY;

CREATE VIEW IF NOT EXISTS ads_decision_trace_event AS
SELECT
    tenant_id,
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
WHERE tenant_id > 0 AND ((event_origin = 'SERVER' AND event_type IN (
    'agent_chat_response', 'paper_trading_signal', 'alert_brief_generated'
))
OR (event_origin = 'CLIENT' AND event_type IN (
    'agent_chat_feedback', 'alert_action', 'alert_view_duration', 'evidence_drilldown'
)))
UNION ALL
SELECT
    toUInt64(0) AS tenant_id,
    model_signal.decided_at AS event_time,
    'model_signal' AS event_type,
    concat(concat('model:', hex(SHA256(toJSONString(tuple(
        model_signal.std_symbol, model_signal.timeframe, model_signal.model_name,
        toUnixTimestamp(model_signal.ts), model_signal.model_version, model_signal.feature_version
    ))))), if(model_signal.decision_id = '', '', concat(':', model_signal.decision_id))) AS decision_trace_id,
    'MODEL_SIGNAL' AS decision_source,
    'SUGGESTION' AS event_role,
    '' AS alert_id,
    model_signal.std_symbol AS symbol,
    toUnixTimestamp64Milli(model_signal.decided_at) AS decision_trigger_ts_ms,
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
FROM ads_model_signal_1m AS model_signal FINAL
WHERE model_signal.model_version != '' AND model_signal.feature_version != ''
UNION ALL
SELECT
    toUInt64(0) AS tenant_id,
    model_outcome.evaluated_at AS event_time,
    'model_signal_outcome' AS event_type,
    concat(concat('model:', hex(SHA256(toJSONString(tuple(
        model_outcome.std_symbol, model_outcome.timeframe, model_outcome.model_name,
        toUnixTimestamp(model_outcome.signal_ts), model_outcome.model_version, model_outcome.feature_version
    ))))), if(model_outcome.decision_id = '', '', concat(':', model_outcome.decision_id))) AS decision_trace_id,
    'MODEL_SIGNAL' AS decision_source,
    'OUTCOME' AS event_role,
    '' AS alert_id,
    model_outcome.std_symbol AS symbol,
    toUnixTimestamp64Milli(model_outcome.decided_at) AS decision_trigger_ts_ms,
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
FROM ads_signal_outcome_eval_1m AS model_outcome FINAL
WHERE model_outcome.model_version != '' AND model_outcome.feature_version != '';

CREATE VIEW IF NOT EXISTS ads_paper_trading_fixed_horizon_outcome_1m AS
WITH canonical_bars AS (
    SELECT std_symbol, open_time, close, low, high
    FROM dws_kline_1m FINAL
)
SELECT
    base.tenant_id,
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
        signal.tenant_id,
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
    INNER JOIN canonical_bars entry
        ON entry.std_symbol = signal.symbol
        AND entry.open_time = toDateTime(intDiv(signal.last_bar_ts_ms, 1000))
    INNER JOIN canonical_bars exit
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

CREATE VIEW IF NOT EXISTS ads_decision_quality_fact AS
SELECT
    tenant_id,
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
        tenant_id,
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
        tenant_id,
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
GROUP BY tenant_id, decision_trace_id;

CREATE VIEW IF NOT EXISTS ads_decision_quality_horizon_fact AS
SELECT
    base.tenant_id,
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
        tenant_id,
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
            tenant_id,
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
            tenant_id,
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
    GROUP BY tenant_id, decision_trace_id, source_outcome_horizon_minutes
) outcome ON outcome.tenant_id = base.tenant_id AND outcome.decision_trace_id = base.decision_trace_id
WHERE base.has_suggestion;

CREATE VIEW IF NOT EXISTS ads_model_active_decision AS
SELECT std_symbol, timeframe, ts, model_name, signal, score,
       gate_status, gate_action, recommendation_status, updated_at,
       model_version, feature_version, feature_ts, training_window,
       decision_id, decision_context_hash, decided_at, evaluation_ts, snapshot_digest, input_json
FROM ads_model_signal_1m FINAL
WHERE active_path = 1 AND decision_id != ''
UNION ALL
SELECT std_symbol, timeframe, ts, model_name, signal, score,
       gate_status, gate_action, recommendation_status, updated_at,
       model_version, feature_version, feature_ts, training_window,
       '' AS decision_id, '' AS decision_context_hash, toDateTime64(updated_at, 3, 'UTC') AS decided_at,
       ts AS evaluation_ts, '' AS snapshot_digest, '' AS input_json
FROM ads_model_signal_active_1m FINAL;

CREATE VIEW IF NOT EXISTS v_dws_kline_5m_current AS
SELECT std_symbol, open_time,
       tupleElement(payload, 1) AS close_time,
       tupleElement(payload, 2) AS open,
       tupleElement(payload, 3) AS high,
       tupleElement(payload, 4) AS low,
       tupleElement(payload, 5) AS close,
       tupleElement(payload, 6) AS volume,
       tupleElement(payload, 7) AS quote_volume,
       tupleElement(payload, 8) AS trades,
       tupleElement(payload, 9) AS version,
       tupleElement(required_inputs, 1) AS source_times,
       tupleElement(required_inputs, 2) AS source_revisions,
       first_available AS updated_at
FROM (
    SELECT std_symbol, open_time, required_inputs,
           argMinIf(tuple(close_time, open, high, low, close, volume, quote_volume, trades, version), updated_at, (source_times, source_revisions) = required_inputs) AS payload,
           minIf(updated_at, (source_times, source_revisions) = required_inputs) AS first_available
    FROM (
        SELECT *, maxMap(source_times, source_revisions) OVER (PARTITION BY std_symbol, open_time) AS required_inputs
        FROM dws_kline_5m
    )
    GROUP BY std_symbol, open_time, required_inputs
    HAVING throwIf(countIf((source_times, source_revisions) = required_inputs) = 0, 'Candle input revisions require recomputation') = 0
       AND throwIf(uniqExactIf(tuple(close_time, open, high, low, close, volume, quote_volume, trades, version), (source_times, source_revisions) = required_inputs) > 1, 'Candle input revisions have conflicting measurements') = 0
);

CREATE VIEW IF NOT EXISTS v_dws_kline_15m_current AS
SELECT std_symbol, open_time,
       tupleElement(payload, 1) AS close_time,
       tupleElement(payload, 2) AS open,
       tupleElement(payload, 3) AS high,
       tupleElement(payload, 4) AS low,
       tupleElement(payload, 5) AS close,
       tupleElement(payload, 6) AS volume,
       tupleElement(payload, 7) AS quote_volume,
       tupleElement(payload, 8) AS trades,
       tupleElement(payload, 9) AS version,
       tupleElement(required_inputs, 1) AS source_times,
       tupleElement(required_inputs, 2) AS source_revisions,
       first_available AS updated_at
FROM (
    SELECT std_symbol, open_time, required_inputs,
           argMinIf(tuple(close_time, open, high, low, close, volume, quote_volume, trades, version), updated_at, (source_times, source_revisions) = required_inputs) AS payload,
           minIf(updated_at, (source_times, source_revisions) = required_inputs) AS first_available
    FROM (
        SELECT *, maxMap(source_times, source_revisions) OVER (PARTITION BY std_symbol, open_time) AS required_inputs
        FROM dws_kline_15m
    )
    GROUP BY std_symbol, open_time, required_inputs
    HAVING throwIf(countIf((source_times, source_revisions) = required_inputs) = 0, 'Candle input revisions require recomputation') = 0
       AND throwIf(uniqExactIf(tuple(close_time, open, high, low, close, volume, quote_volume, trades, version), (source_times, source_revisions) = required_inputs) > 1, 'Candle input revisions have conflicting measurements') = 0
);

CREATE VIEW IF NOT EXISTS v_dws_kline_1h_current AS
SELECT std_symbol, open_time,
       tupleElement(payload, 1) AS close_time,
       tupleElement(payload, 2) AS open,
       tupleElement(payload, 3) AS high,
       tupleElement(payload, 4) AS low,
       tupleElement(payload, 5) AS close,
       tupleElement(payload, 6) AS volume,
       tupleElement(payload, 7) AS quote_volume,
       tupleElement(payload, 8) AS trades,
       tupleElement(payload, 9) AS version,
       tupleElement(required_inputs, 1) AS source_times,
       tupleElement(required_inputs, 2) AS source_revisions,
       first_available AS updated_at
FROM (
    SELECT std_symbol, open_time, required_inputs,
           argMinIf(tuple(close_time, open, high, low, close, volume, quote_volume, trades, version), updated_at, (source_times, source_revisions) = required_inputs) AS payload,
           minIf(updated_at, (source_times, source_revisions) = required_inputs) AS first_available
    FROM (
        SELECT *, maxMap(source_times, source_revisions) OVER (PARTITION BY std_symbol, open_time) AS required_inputs
        FROM dws_kline_1h
    )
    GROUP BY std_symbol, open_time, required_inputs
    HAVING throwIf(countIf((source_times, source_revisions) = required_inputs) = 0, 'Candle input revisions require recomputation') = 0
       AND throwIf(uniqExactIf(tuple(close_time, open, high, low, close, volume, quote_volume, trades, version), (source_times, source_revisions) = required_inputs) > 1, 'Candle input revisions have conflicting measurements') = 0
);

CREATE VIEW IF NOT EXISTS v_ads_feature_observations AS
SELECT facts.*, publications.first_acknowledged, publications.published
FROM ads_feature_snapshot_1m AS facts
LEFT JOIN (
    SELECT fact_id, min(acknowledged_at) AS first_acknowledged, toUInt8(1) AS published
    FROM ads_feature_publication GROUP BY fact_id
) AS publications USING (fact_id);

CREATE VIEW IF NOT EXISTS v_ads_feature_snapshot_current AS
SELECT std_symbol, timeframe, ts, feature_version,
       tupleElement(payload, 1) AS rsi,
       tupleElement(payload, 2) AS macd,
       tupleElement(payload, 3) AS vol,
       tupleElement(payload, 4) AS macd_ratio,
       tupleElement(payload, 5) AS realized_volatility_20,
       tupleElement(payload, 6) AS trend,
       tupleElement(payload, 7) AS source_window_start,
       tupleElement(payload, 8) AS source_window_end,
       tupleElement(payload, 9) AS lookback_bars,
       tupleElement(payload, 10) AS feature_set_hash,
       tupleElement(payload, 11) AS closed_at,
       tupleElement(payload, 12) AS feature_spec_digest,
       tupleElement(payload, 13) AS fact_id,
       required_revisions AS source_revisions,
       first_available AS available_at,
       first_available AS updated_at
FROM (
    SELECT std_symbol, timeframe, ts, feature_version, required_revisions,
           argMinIf(tuple(rsi, macd, vol, macd_ratio, realized_volatility_20, trend, source_window_start, source_window_end, lookback_bars, feature_set_hash, closed_at, feature_spec_digest, fact_id), greatest(available_at, first_acknowledged), (source_revisions = required_revisions AND ifNull(published, 0) = 1)) AS payload,
           minIf(greatest(available_at, first_acknowledged), (source_revisions = required_revisions AND ifNull(published, 0) = 1)) AS first_available
    FROM (
        SELECT *, maxForEach(source_revisions) OVER (PARTITION BY std_symbol, timeframe, ts, feature_version) AS required_revisions
        FROM v_ads_feature_observations
    )
    GROUP BY std_symbol, timeframe, ts, feature_version, required_revisions
    HAVING throwIf(countIf((source_revisions = required_revisions AND ifNull(published, 0) = 1)) = 0, 'Feature input revisions require recomputation or publication') = 0
       AND throwIf(uniqExactIf(feature_set_hash, (source_revisions = required_revisions AND ifNull(published, 0) = 1)) > 1, 'Feature input revisions have conflicting measurements') = 0
);

CREATE VIEW IF NOT EXISTS v_ads_feature_snapshot_at AS
SELECT std_symbol, timeframe, ts, feature_version,
       tupleElement(payload, 1) AS rsi,
       tupleElement(payload, 2) AS macd,
       tupleElement(payload, 3) AS vol,
       tupleElement(payload, 4) AS macd_ratio,
       tupleElement(payload, 5) AS realized_volatility_20,
       tupleElement(payload, 6) AS trend,
       tupleElement(payload, 7) AS source_window_start,
       tupleElement(payload, 8) AS source_window_end,
       tupleElement(payload, 9) AS lookback_bars,
       tupleElement(payload, 10) AS feature_set_hash,
       tupleElement(payload, 11) AS closed_at,
       tupleElement(payload, 12) AS feature_spec_digest,
       tupleElement(payload, 13) AS fact_id,
       required_revisions AS source_revisions,
       first_available AS available_at,
       first_available AS updated_at
FROM (
    SELECT std_symbol, timeframe, ts, feature_version, required_revisions,
           argMinIf(tuple(rsi, macd, vol, macd_ratio, realized_volatility_20, trend, source_window_start, source_window_end, lookback_bars, feature_set_hash, closed_at, feature_spec_digest, fact_id), greatest(available_at, first_acknowledged), (source_revisions = required_revisions AND ifNull(published, 0) = 1)) AS payload,
           minIf(greatest(available_at, first_acknowledged), (source_revisions = required_revisions AND ifNull(published, 0) = 1)) AS first_available
    FROM (
        SELECT *, maxForEach(source_revisions) OVER (PARTITION BY std_symbol, timeframe, ts, feature_version) AS required_revisions
        FROM v_ads_feature_observations
        WHERE ifNull(published, 0) = 1
          AND ts <= {observed_at:DateTime64(3, 'UTC')}
          AND greatest(available_at, first_acknowledged) <= {observed_at:DateTime64(3, 'UTC')}
    )
    GROUP BY std_symbol, timeframe, ts, feature_version, required_revisions
    HAVING throwIf(countIf((source_revisions = required_revisions AND ifNull(published, 0) = 1)) = 0, 'Feature input revisions require recomputation or publication') = 0
       AND throwIf(uniqExactIf(feature_set_hash, (source_revisions = required_revisions AND ifNull(published, 0) = 1)) > 1, 'Feature input revisions have conflicting measurements') = 0
);
