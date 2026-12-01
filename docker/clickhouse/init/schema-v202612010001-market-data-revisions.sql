-- 协调重置发布：迁移前停止受影响写入方，并清理对应旧数据与状态。
-- 不复制旧格式记录，也不为旧数据分配伪造来源修订。

-- 事实 INSERT 成功返回后才记录发布确认时间。
CREATE TABLE IF NOT EXISTS ads_feature_publication (
    fact_id FixedString(64),
    feature_ts DateTime,
    acknowledged_at DateTime64(3, 'UTC') DEFAULT now64(3, 'UTC'),
    CONSTRAINT valid_publication CHECK match(fact_id, '^[0-9a-f]{64}$')
) ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(feature_ts)
ORDER BY (fact_id, acknowledged_at)
TTL feature_ts + INTERVAL 180 DAY;

SELECT throwIf(((SELECT count() FROM (SELECT 1 FROM dws_kline_1m LIMIT 1)) + (SELECT count() FROM (SELECT 1 FROM dws_kline_5m LIMIT 1)) + (SELECT count() FROM (SELECT 1 FROM dws_kline_15m LIMIT 1)) + (SELECT count() FROM (SELECT 1 FROM dws_kline_1h LIMIT 1)) + (SELECT count() FROM (SELECT 1 FROM kline_data LIMIT 1)) + (SELECT count() FROM (SELECT 1 FROM ads_feature_snapshot_1m LIMIT 1)) + (SELECT count() FROM (SELECT 1 FROM ads_feature_publication LIMIT 1))) > 0, 'Clear affected market data before applying the revision contract');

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

CREATE OR REPLACE TABLE dws_kline_1m (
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

CREATE OR REPLACE TABLE dws_kline_5m (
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

CREATE OR REPLACE VIEW v_dws_kline_5m_current AS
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

CREATE OR REPLACE TABLE dws_kline_15m (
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

CREATE OR REPLACE VIEW v_dws_kline_15m_current AS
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

CREATE OR REPLACE TABLE dws_kline_1h (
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

CREATE OR REPLACE VIEW v_dws_kline_1h_current AS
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

CREATE OR REPLACE TABLE kline_data (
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
    insert_time DateTime DEFAULT now() COMMENT '插入时间'
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(open_time)
ORDER BY (symbol, interval, open_time)
TTL open_time + INTERVAL 90 DAY
SETTINGS index_granularity = 8192;
ALTER TABLE kline_data ADD INDEX IF NOT EXISTS idx_close_time close_time TYPE minmax GRANULARITY 3;

CREATE OR REPLACE TABLE ads_feature_snapshot_1m (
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

CREATE OR REPLACE VIEW v_ads_feature_observations AS
SELECT facts.*, publications.first_acknowledged, publications.published
FROM ads_feature_snapshot_1m AS facts
LEFT JOIN (
    SELECT fact_id, min(acknowledged_at) AS first_acknowledged, toUInt8(1) AS published
    FROM ads_feature_publication GROUP BY fact_id
) AS publications USING (fact_id);

CREATE OR REPLACE VIEW v_ads_feature_snapshot_current AS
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

-- 时点过滤先于修订收敛，后来的修订不能抹去较早决策可见的证据。
CREATE OR REPLACE VIEW v_ads_feature_snapshot_at AS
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
