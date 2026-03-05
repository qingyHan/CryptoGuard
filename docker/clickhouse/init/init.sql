-- ========================================
-- 加密货币异常交易实时预警系统 - ClickHouse初始化脚本
-- ========================================

CREATE DATABASE IF NOT EXISTS crypto_data;

USE crypto_data;

-- ========================================
-- 实时交易明细表
-- ========================================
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

-- ========================================
-- K线数据表
-- ========================================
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
    insert_time DateTime DEFAULT now() COMMENT '插入时间'
) ENGINE = ReplacingMergeTree(insert_time)
PARTITION BY toYYYYMM(open_time)
ORDER BY (symbol, interval, open_time)
TTL open_time + INTERVAL 90 DAY
SETTINGS index_granularity = 8192;

-- 创建索引加速查询
ALTER TABLE kline_data ADD INDEX IF NOT EXISTS idx_close_time close_time TYPE minmax GRANULARITY 3;

-- ========================================
-- 交易量分钟统计物化视图
-- ========================================
CREATE MATERIALIZED VIEW IF NOT EXISTS trade_volume_1min
ENGINE = SummingMergeTree()
PARTITION BY toYYYYMMDD(minute_time)
ORDER BY (symbol, minute_time)
AS SELECT
    symbol,
    toStartOfMinute(event_time) AS minute_time,
    count() AS trade_count,
    sum(amount) AS total_amount,
    sum(quantity) AS total_quantity
FROM trade_details
GROUP BY symbol, minute_time;

-- ========================================
-- 市场统计表
-- ========================================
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

-- ========================================
-- 注意：不插入示例数据，所有数据应由Flink实时采集和聚合生成
-- ========================================

-- ========================================
-- 2.0 数据分层表 (ODS/DWD/DWS/ADS)
-- ========================================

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
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time)
TTL event_time + INTERVAL 60 DAY;

CREATE TABLE IF NOT EXISTS dws_fused_ticker_1s (
    std_symbol String CODEC(ZSTD(3)),
    fused_price Decimal(18, 8) CODEC(ZSTD(3)),
    source_prices Map(String, Decimal(18, 8)),
    source_weights Map(String, Decimal(10, 6)),
    confidence Decimal(5, 4) CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3))
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 30 DAY;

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
    trades UInt32 CODEC(T64, ZSTD(3))
) ENGINE = MergeTree()
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 90 DAY;

-- LT3: 多时间周期 DWS 表 (5m / 15m / 1h)
-- 与 dws_kline_1m 结构完全一致，仅 TTL 和注释不同。
-- 由 KlineAggregationJob 中对应的 TumblingEventTimeWindows 写入。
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
    trades UInt32 CODEC(T64, ZSTD(3))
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
    trades UInt32 CODEC(T64, ZSTD(3))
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
    trades UInt32 CODEC(T64, ZSTD(3))
) ENGINE = MergeTree()
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 730 DAY;

CREATE TABLE IF NOT EXISTS ads_feature_snapshot_1m (
    std_symbol String CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3)),
    rsi Decimal(10, 4) CODEC(ZSTD(3)),
    macd Decimal(10, 6) CODEC(ZSTD(3)),
    vol Decimal(18, 8) CODEC(ZSTD(3)),
    trend String CODEC(ZSTD(3)),
    INDEX idx_rsi rsi TYPE minmax GRANULARITY 4,
    INDEX idx_trend trend TYPE set(10) GRANULARITY 4
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ads_model_signal_1m (
    std_symbol String,
    ts DateTime,
    model_name String,
    signal String,
    score Decimal(8, 6)
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 180 DAY;

CREATE TABLE IF NOT EXISTS ads_model_drift_1h (
    std_symbol String,
    ts DateTime,
    model_name String,
    drift_score Decimal(8, 6),
    rsi_shift Decimal(8, 6),
    macd_shift Decimal(8, 6),
    vol_shift Decimal(8, 6),
    status String
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 180 DAY;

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

-- LT6: 跨交易所套利预警表
-- 由 CrossExchangeArbitrageJob 写入，保留 180 天供回溯分析。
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

SELECT 'ClickHouse database initialized successfully!' as status;
SELECT 'Tables created, waiting for real-time data from Flink' as info;
