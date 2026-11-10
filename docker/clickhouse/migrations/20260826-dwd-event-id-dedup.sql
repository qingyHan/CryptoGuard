-- ============================================================
-- DWD 成交事件稳定身份迁移
--
-- 目的：DWD 不能再使用空 trade_id 作为去重键。没有交易所原生 tradeId
-- 的事件由 TradeEvent.stableEventId 生成内容身份；存量行生成稳定 legacy
-- 身份，避免同秒同标的多笔成交被 ReplacingMergeTree 误并。
-- 执行前暂停 DwdEtlJob，并在验证完成前保留备份表。
-- ============================================================

-- 执行时通过 clickhouse-client --database 选择已确认的维护目标。
SELECT throwIf(currentDatabase() != {target_database:String}, 'Unexpected migration database');

CREATE TABLE IF NOT EXISTS dwd_trade_norm_event_id_20260826 (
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
) ENGINE = ReplacingMergeTree(ingest_time)
PARTITION BY toYYYYMMDD(event_time)
ORDER BY (std_symbol, event_time, exchange, event_id)
TTL event_time + INTERVAL 60 DAY;

INSERT INTO dwd_trade_norm_event_id_20260826
SELECT
    argMax(exchange, ingest_time_src) AS exchange,
    argMax(source_symbol, ingest_time_src) AS source_symbol,
    std_symbol,
    event_time,
    max(ingest_time_src) AS ingest_time,
    event_id_derived AS event_id,
    trade_id,
    argMax(side, ingest_time_src) AS side,
    argMax(price, ingest_time_src) AS price,
    argMax(qty, ingest_time_src) AS qty,
    argMax(quote_qty, ingest_time_src) AS quote_qty,
    argMax(latency_ms, ingest_time_src) AS latency_ms,
    argMax(dq_score, ingest_time_src) AS dq_score
FROM (
    SELECT
        *,
        ingest_time AS ingest_time_src,
        concat('legacy:', toString(cityHash64(
            tuple(exchange, source_symbol, std_symbol, event_time, trade_id,
                  side, price, qty, quote_qty)))) AS event_id_derived
    FROM dwd_trade_norm
)
GROUP BY std_symbol, event_time, event_id_derived, trade_id;

RENAME TABLE dwd_trade_norm TO dwd_trade_norm_pre_event_id_20260826,
             dwd_trade_norm_event_id_20260826 TO dwd_trade_norm;

-- 验证：
-- SELECT countIf(event_id = ''), count(), uniqExact(event_id) FROM dwd_trade_norm FINAL;
-- SELECT std_symbol, event_time, exchange, event_id, count()
-- FROM dwd_trade_norm FINAL GROUP BY 1,2,3,4 HAVING count() > 1;
