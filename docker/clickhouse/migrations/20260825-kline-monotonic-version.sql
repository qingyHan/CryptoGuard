-- ============================================================
-- 存量部署迁移：DWS K 线表增加单调版本列
--
-- 背景：旧表以 updated_at DateTime 作为 ReplacingMergeTree 版本，只有秒级
-- 精度。同一自然键在一秒内被重算时会产生版本并列，最终保留哪一行不确定。
-- 新写入链路使用 UInt64 version（毫秒时间 + subtask + 同毫秒序号）。
--
-- 仅适用于 version 列不存在的旧表。执行前必须暂停 KlineAggregationJob 和
-- HistoryBackfillJob，避免搬数与切表期间继续写入。
--
-- 执行：
--   clickhouse-client --multiquery < 20260825-kline-monotonic-version.sql
--
-- 回滚：四张 _pre_version_20260825 表会保留，验证前不要删除；如需回滚，
-- 在停写状态下将当前表改名，再把对应备份表改回原名。
--
-- 历史限制：旧 updated_at 只有秒级，无法恢复同一秒内真实的先后顺序。
-- 迁移使用“更新时间 + 行内容哈希”稳定选择一行，从此后的新写入才具备
-- 真正的单调版本语义。
-- ============================================================

-- 执行时通过 clickhouse-client --database 选择已确认的维护目标。
SELECT throwIf(currentDatabase() != {target_database:String}, 'Unexpected migration database');

-- 避免 SELECT 输出别名（open/close/updated_at）反向替换同名源列。
SET prefer_column_name_to_alias = 1;

CREATE TABLE IF NOT EXISTS dws_kline_1m_versioned_20260825 (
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
    updated_at DateTime64(3) CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 90 DAY;

INSERT INTO dws_kline_1m_versioned_20260825
SELECT
    std_symbol,
    open_time,
    argMax(close_time, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close_time,
    argMax(open, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS open,
    argMax(high, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS high,
    argMax(low, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS low,
    argMax(close, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close,
    argMax(volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS volume,
    argMax(quote_volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS quote_volume,
    argMax(trades, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS trades,
    bitShiftLeft(toUInt64(toUnixTimestamp64Milli(toDateTime64(max(updated_at), 3))), 20)
        + bitAnd(cityHash64(std_symbol, toString(open_time), toString(max(updated_at))), toUInt64(1048575)) AS version,
    toDateTime64(max(updated_at), 3) AS updated_at
FROM dws_kline_1m
GROUP BY std_symbol, open_time;

CREATE TABLE IF NOT EXISTS dws_kline_5m_versioned_20260825 AS dws_kline_1m_versioned_20260825
ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 180 DAY;

INSERT INTO dws_kline_5m_versioned_20260825
SELECT
    std_symbol,
    open_time,
    argMax(close_time, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close_time,
    argMax(open, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS open,
    argMax(high, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS high,
    argMax(low, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS low,
    argMax(close, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close,
    argMax(volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS volume,
    argMax(quote_volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS quote_volume,
    argMax(trades, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS trades,
    bitShiftLeft(toUInt64(toUnixTimestamp64Milli(toDateTime64(max(updated_at), 3))), 20)
        + bitAnd(cityHash64(std_symbol, toString(open_time), toString(max(updated_at))), toUInt64(1048575)) AS version,
    toDateTime64(max(updated_at), 3) AS updated_at
FROM dws_kline_5m
GROUP BY std_symbol, open_time;

CREATE TABLE IF NOT EXISTS dws_kline_15m_versioned_20260825 AS dws_kline_1m_versioned_20260825
ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 365 DAY;

INSERT INTO dws_kline_15m_versioned_20260825
SELECT
    std_symbol,
    open_time,
    argMax(close_time, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close_time,
    argMax(open, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS open,
    argMax(high, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS high,
    argMax(low, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS low,
    argMax(close, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close,
    argMax(volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS volume,
    argMax(quote_volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS quote_volume,
    argMax(trades, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS trades,
    bitShiftLeft(toUInt64(toUnixTimestamp64Milli(toDateTime64(max(updated_at), 3))), 20)
        + bitAnd(cityHash64(std_symbol, toString(open_time), toString(max(updated_at))), toUInt64(1048575)) AS version,
    toDateTime64(max(updated_at), 3) AS updated_at
FROM dws_kline_15m
GROUP BY std_symbol, open_time;

CREATE TABLE IF NOT EXISTS dws_kline_1h_versioned_20260825 AS dws_kline_1m_versioned_20260825
ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (std_symbol, open_time)
TTL open_time + INTERVAL 730 DAY;

INSERT INTO dws_kline_1h_versioned_20260825
SELECT
    std_symbol,
    open_time,
    argMax(close_time, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close_time,
    argMax(open, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS open,
    argMax(high, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS high,
    argMax(low, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS low,
    argMax(close, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS close,
    argMax(volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS volume,
    argMax(quote_volume, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS quote_volume,
    argMax(trades, tuple(updated_at, cityHash64(toString(tuple(close_time, open, high, low, close, volume, quote_volume, trades))))) AS trades,
    bitShiftLeft(toUInt64(toUnixTimestamp64Milli(toDateTime64(max(updated_at), 3))), 20)
        + bitAnd(cityHash64(std_symbol, toString(open_time), toString(max(updated_at))), toUInt64(1048575)) AS version,
    toDateTime64(max(updated_at), 3) AS updated_at
FROM dws_kline_1h
GROUP BY std_symbol, open_time;

RENAME TABLE
    dws_kline_1m TO dws_kline_1m_pre_version_20260825,
    dws_kline_1m_versioned_20260825 TO dws_kline_1m,
    dws_kline_5m TO dws_kline_5m_pre_version_20260825,
    dws_kline_5m_versioned_20260825 TO dws_kline_5m,
    dws_kline_15m TO dws_kline_15m_pre_version_20260825,
    dws_kline_15m_versioned_20260825 TO dws_kline_15m,
    dws_kline_1h TO dws_kline_1h_pre_version_20260825,
    dws_kline_1h_versioned_20260825 TO dws_kline_1h;

-- 验证（人工执行）：
-- SELECT table, engine_full FROM system.tables
-- WHERE database = currentDatabase() AND table LIKE 'dws_kline_%';
-- SELECT count(), uniqExact(tuple(std_symbol, open_time)) FROM dws_kline_1m FINAL;
-- SELECT countIf(version = 0), min(version), max(version) FROM dws_kline_1m;
-- 四张新表验证无误并完成一次重启演练后，才可人工删除备份表。
