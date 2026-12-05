-- 只确认新合同写入的决策。既有决策保留原样，历史可知时间仍为未知。
ALTER TABLE ads_model_signal_1m
    ADD COLUMN IF NOT EXISTS publication_required UInt8 DEFAULT 0;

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
