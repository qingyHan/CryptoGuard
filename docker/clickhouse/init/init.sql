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
SETTINGS index_granularity = 8192;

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
    volume Decimal(18, 8) COMMENT '成交量',
    quote_volume Decimal(20, 8) COMMENT '成交额',
    trades UInt32 COMMENT '成交笔数',
    insert_time DateTime DEFAULT now() COMMENT '插入时间'
) ENGINE = ReplacingMergeTree(insert_time)
PARTITION BY (symbol, interval, toYYYYMM(open_time))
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
PARTITION BY (symbol, toYYYYMMDD(stat_time))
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
    exchange String,
    source_symbol String,
    std_symbol String,
    event_time DateTime,
    ingest_time DateTime,
    trade_id String,
    side String,
    price Decimal(18, 8),
    qty Decimal(18, 8),
    quote_qty Decimal(20, 8),
    latency_ms UInt32,
    dq_score Decimal(5, 4),
    raw_json String
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time)
TTL event_time + INTERVAL 30 DAY;

CREATE TABLE IF NOT EXISTS dwd_trade_norm (
    exchange String,
    source_symbol String,
    std_symbol String,
    event_time DateTime,
    ingest_time DateTime,
    trade_id String,
    side String,
    price Decimal(18, 8),
    qty Decimal(18, 8),
    quote_qty Decimal(20, 8),
    latency_ms UInt32,
    dq_score Decimal(5, 4)
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time)
TTL event_time + INTERVAL 60 DAY;

CREATE TABLE IF NOT EXISTS dws_fused_ticker_1s (
    std_symbol String,
    fused_price Decimal(18, 8),
    source_prices Map(String, Decimal(18, 8)),
    source_weights Map(String, Decimal(10, 6)),
    confidence Decimal(5, 4),
    ts DateTime
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 30 DAY;

CREATE TABLE IF NOT EXISTS dws_kline_1m (
    std_symbol String,
    open_time DateTime,
    close_time DateTime,
    open Decimal(18, 8),
    high Decimal(18, 8),
    low Decimal(18, 8),
    close Decimal(18, 8),
    volume Decimal(18, 8),
    quote_volume Decimal(20, 8),
    trades UInt32
) ENGINE = MergeTree()
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 90 DAY;

CREATE TABLE IF NOT EXISTS ads_feature_snapshot_1m (
    std_symbol String,
    ts DateTime,
    rsi Decimal(10, 4),
    macd Decimal(10, 6),
    vol Decimal(18, 8),
    trend String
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

SELECT 'ClickHouse database initialized successfully!' as status;
SELECT 'Tables created, waiting for real-time data from Flink' as info;
