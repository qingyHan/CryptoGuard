-- ============================================================
-- 存量部署迁移：dwd_trade_norm / dws_fused_ticker_1s
-- MergeTree → ReplacingMergeTree（去除 at-least-once 重放残留的重复行）
--
-- 背景：Flink ClickHouse sink 是 at-least-once（AbstractClickHouseSinkWriter），
-- 故障恢复会重放已 flush 未 ack 的 batch。普通 MergeTree 不去重 → 重复行永久留存，
-- 基于 trade 明细的成交量/VWAP 类查询在恢复后可能重复计数。
--
-- 适用范围：仅"已有数据的存量部署"。全新部署由 init/schema-00-layered.sql
-- 直接建出 ReplacingMergeTree，无需本脚本。
--
-- 执行方式（停写窗口执行；DwdEtlJob/融合作业暂停或接受窗口内秒级数据丢失）：
-- clickhouse-client --multiquery < 20260611-dedup-trade-tables.sql
--
-- 回滚：RENAME 是原子的；_legacy 表保留至人工确认后再 DROP。
-- ============================================================

-- 执行时通过 clickhouse-client --database 选择已确认的维护目标。
SELECT throwIf(currentDatabase() != {target_database:String}, 'Unexpected migration database');

-- ── 1. dwd_trade_norm ──────────────────────────────────────
-- 新排序键追加 (exchange, trade_id) 作为唯一性尾缀，版本列 ingest_time。
CREATE TABLE IF NOT EXISTS dwd_trade_norm_deduplicated (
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
) ENGINE = ReplacingMergeTree(ingest_time)
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time, exchange, trade_id)
TTL event_time + INTERVAL 60 DAY;

-- 搬数即去重：argMax 按 ingest_time 取每个自然键的最新一行
INSERT INTO dwd_trade_norm_deduplicated
SELECT
    argMax(exchange, ingest_time)      AS exchange,
    argMax(source_symbol, ingest_time) AS source_symbol,
    std_symbol,
    event_time,
    max(ingest_time)                   AS ingest_time,
    trade_id,
    argMax(side, ingest_time)          AS side,
    argMax(price, ingest_time)         AS price,
    argMax(qty, ingest_time)           AS qty,
    argMax(quote_qty, ingest_time)     AS quote_qty,
    argMax(latency_ms, ingest_time)    AS latency_ms,
    argMax(dq_score, ingest_time)      AS dq_score
FROM dwd_trade_norm
GROUP BY std_symbol, event_time, exchange, trade_id;

RENAME TABLE dwd_trade_norm TO dwd_trade_norm_legacy,
             dwd_trade_norm_deduplicated TO dwd_trade_norm;

-- ── 2. dws_fused_ticker_1s ─────────────────────────────────
-- (std_symbol, ts) 即自然键；无版本列，任意保留一行（融合计算确定性）。
CREATE TABLE IF NOT EXISTS dws_fused_ticker_1s_v2 (
    std_symbol String CODEC(ZSTD(3)),
    fused_price Decimal(18, 8) CODEC(ZSTD(3)),
    source_prices Map(String, Decimal(18, 8)),
    source_weights Map(String, Decimal(10, 6)),
    confidence Decimal(5, 4) CODEC(ZSTD(3)),
    ts DateTime CODEC(DoubleDelta, ZSTD(3))
) ENGINE = ReplacingMergeTree()
PARTITION BY toYYYYMMDD(ts)
ORDER BY (std_symbol, ts)
TTL ts + INTERVAL 30 DAY
SETTINGS max_suspicious_broken_parts = 500;

INSERT INTO dws_fused_ticker_1s_v2
SELECT
    std_symbol,
    any(fused_price)    AS fused_price,
    any(source_prices)  AS source_prices,
    any(source_weights) AS source_weights,
    any(confidence)     AS confidence,
    ts
FROM dws_fused_ticker_1s
GROUP BY std_symbol, ts;

RENAME TABLE dws_fused_ticker_1s TO dws_fused_ticker_1s_legacy,
             dws_fused_ticker_1s_v2 TO dws_fused_ticker_1s;

-- ── 3. 验证（人工执行，确认后再 DROP legacy）──────────────
-- SELECT count() FROM dwd_trade_norm;          -- 应 ≤ legacy 行数
-- SELECT count() FROM dwd_trade_norm_legacy;
-- SELECT count() FROM (SELECT std_symbol, event_time, exchange, trade_id
-- FROM dwd_trade_norm GROUP BY 1,2,3,4 HAVING count() > 1);  -- 应为 0（merge 后）
-- DROP TABLE dwd_trade_norm_legacy;
-- DROP TABLE dws_fused_ticker_1s_legacy;

-- ── 查询口径说明 ────────────────────────────────────────────
-- Replacing 去重发生在后台 merge，merge 前的查询仍可能看到重复行。
-- 对一致性敏感的查询两种口径任选：
-- a) SELECT ... FROM dwd_trade_norm FINAL WHERE ...        （小范围扫描可接受）
-- b) GROUP BY std_symbol, event_time, exchange, trade_id 聚合去重（大范围扫描推荐）
-- 现有读方（TradeSourceImpl/LatencyMonitorService/ReleaseGateService/
-- StorageGovernanceService 等）的统计多为趋势/监控用途，短暂重复可容忍；
-- 若未来出现资金口径计算，必须显式选 a 或 b。
