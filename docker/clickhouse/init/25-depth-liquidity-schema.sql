-- 盘口深度纵深指标。该文件对全新部署和存量 Docker volume 均幂等。
CREATE DATABASE IF NOT EXISTS crypto_data;

USE crypto_data;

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
-- Flink JDBC sink 是 at-least-once；同一交易所、标的、分钟窗口是自然键，
-- 发生 checkpoint 重放时由 processed_at 版本列保留最后一次确定性重算结果。
) ENGINE = ReplacingMergeTree(processed_at)
PARTITION BY toYYYYMM(window_start)
ORDER BY (exchange, std_symbol, window_start)
TTL window_start + INTERVAL 180 DAY;
