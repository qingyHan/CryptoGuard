-- ========================================
-- Shared canonical schema for ODS / DWD / DWS / ADS tables
-- Used by:
-- 1. ClickHouse docker init directory (`/docker-entrypoint-initdb.d`)
-- 2. API ClickHouseSchemaInitializer classpath bootstrap
--
-- Note:
-- Docker may execute this file independently from `init.sql`, so it must
-- remain self-sufficient at the database-selection level.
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
    trade_id String CODEC(ZSTD(3)),
    side String CODEC(ZSTD(3)),
    price Decimal(18, 8) CODEC(ZSTD(3)),
    qty Decimal(18, 8) CODEC(ZSTD(3)),
    quote_qty Decimal(20, 8) CODEC(ZSTD(3)),
    latency_ms UInt32 CODEC(T64, ZSTD(3)),
    dq_score Decimal(5, 4) CODEC(ZSTD(3))
-- [N2 修复] ClickHouse sink 是 at-least-once（见 AbstractClickHouseSinkWriter），
-- Flink 故障恢复会重放已 flush 未 ack 的 batch。DWD 层用 ReplacingMergeTree 按
-- (std_symbol, event_time, exchange, trade_id) 排序键去重，版本列 ingest_time
-- （后到的重放行覆盖先行）。排序键前缀保持 (std_symbol, event_time) 不影响范围扫描。
-- 注意：Replacing 去重发生在后台 merge，强一致读需 FINAL 或 GROUP BY 去重口径。
-- ⚠ 去重键依赖 trade_id 区分同秒同标的的不同成交（event_time 为秒级 DateTime）。
--   DwdTradeClickHouseSink 对 null tradeId 写空串 ""；若某数据源不提供 trade_id，
--   同秒同标的多笔成交会被误并为一笔（成交量低计）。Binance/OKX/Bybit 的逐笔成交流
--   均带 trade id，实际为真；接入新数据源前须确认其提供逐笔 id，否则应在 DWD 前置
--   DQ 拒绝/降级无 id 的成交，而非让其静默坍缩。
) ENGINE = ReplacingMergeTree(ingest_time)
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time, exchange, trade_id)
TTL event_time + INTERVAL 60 DAY;

CREATE TABLE IF NOT EXISTS dws_fused_ticker_1s (
    std_symbol String CODEC(ZSTD(3)),
    fused_price Decimal(18, 8) CODEC(ZSTD(3)),
    source_prices Map(String, Decimal(18, 8)),
    source_weights Map(String, Decimal(10, 6)),
    confidence Decimal(5, 4) CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3))
-- [N2 修复] (std_symbol, ts) 即自然键（每秒每标的一行融合价）。重放产生的同键
-- 重复行由 ReplacingMergeTree 去重；无版本列 = 任意保留一行（融合计算确定性，
-- 同输入重算结果一致，保留哪行等价）。
) ENGINE = ReplacingMergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 30 DAY
-- A1: 1s 高频写入表最易在硬重启时产生 broken part，表级容错放宽到 500
SETTINGS max_suspicious_broken_parts = 500;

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
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(updated_at)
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
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(updated_at)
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
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(updated_at)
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
    updated_at DateTime DEFAULT now() CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(updated_at)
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
    trend String CODEC(ZSTD(3)),
    feature_version String DEFAULT 'technical-1m-v1' CODEC(ZSTD(3)),
    source_window_start DateTime DEFAULT ts CODEC(DoubleDelta, ZSTD(3)),
    source_window_end DateTime DEFAULT ts CODEC(DoubleDelta, ZSTD(3)),
    lookback_bars UInt16 DEFAULT 0 CODEC(T64, ZSTD(3)),
    feature_set_hash String DEFAULT '' CODEC(ZSTD(3)),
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
    feature_version String DEFAULT 'technical-1m-v1',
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
    feature_version String DEFAULT 'technical-1m-v1' CODEC(ZSTD(3)),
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
    outcome String CODEC(ZSTD(3)),
    INDEX idx_model model_name TYPE set(20) GRANULARITY 4,
    INDEX idx_outcome outcome TYPE set(10) GRANULARITY 4
) ENGINE = ReplacingMergeTree(evaluated_at)
PARTITION BY toYYYYMMDD(signal_ts)
ORDER BY (std_symbol, timeframe, model_name, signal_ts, horizon_minutes)
TTL signal_ts + INTERVAL 180 DAY;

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
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(quarantined_at)
ORDER BY (std_symbol, quarantined_at, reason_code)
TTL quarantined_at + INTERVAL 60 DAY;

CREATE TABLE IF NOT EXISTS ads_dq_metrics_1m (
    ts DateTime,
    avg_score Decimal(6, 4),
    missing_rate Decimal(8, 6),
    outlier_rate Decimal(8, 6),
    coverage Decimal(8, 6),
    total_events UInt64,
    outliers UInt64
) ENGINE = MergeTree()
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
) ENGINE = MergeTree()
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
) ENGINE = MergeTree()
PARTITION BY toYYYYMM(detected_at)
ORDER BY (symbol, detected_at)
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
    tokens_in UInt32 CODEC(T64, ZSTD(3)),
    tokens_out UInt32 CODEC(T64, ZSTD(3)),
    latency_ms UInt32 CODEC(T64, ZSTD(3)),
    status LowCardinality(String),
    cost_usd Decimal(10, 6) CODEC(ZSTD(3)),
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

-- [卡 1.10] 认知层 KPI 事件埋点表
-- 收集"用户从告警查看 → 决策完成"全生命周期事件，用于 MTTD / 决策率等 KPI 计算
CREATE TABLE IF NOT EXISTS cog_kpi_event (
    event_time DateTime64(3) DEFAULT now64(3) CODEC(DoubleDelta, ZSTD(3)),
    event_type LowCardinality(String) CODEC(ZSTD(3)),       -- alert_view / alert_action / evidence_drilldown
    alert_id String CODEC(ZSTD(3)),
    symbol String CODEC(ZSTD(3)),
    latency_ms Nullable(UInt64) CODEC(T64, ZSTD(3)),         -- 仅 alert_action 类含
    client_ts Nullable(Int64) CODEC(DoubleDelta, ZSTD(3)),  -- 客户端时钟（毫秒）
    extra_json String DEFAULT '' CODEC(ZSTD(3)),
    INDEX idx_kpi_type event_type TYPE set(10) GRANULARITY 4,
    INDEX idx_kpi_alert alert_id TYPE bloom_filter(0.01) GRANULARITY 4
) ENGINE = MergeTree
PARTITION BY toYYYYMM(event_time)
ORDER BY (event_time, event_type, alert_id)
TTL toDateTime(event_time) + INTERVAL 180 DAY;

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


