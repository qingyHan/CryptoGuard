-- C-13：保留策略种子与 StorageGovernanceService 的清理目标对齐。代码已补上 5 个此前没有清理目标的层
-- （DWS 5m/15m/1h K 线、套利告警、market_stats）；这里补 3 个有清理目标而无种子的层。
-- INSERT IGNORE：可重复执行，已存在的策略（包括运维改过的 TTL）不被覆盖。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

INSERT IGNORE INTO data_retention_policies
    (layer, ttl_days, compress_codec, archive_enabled, active_window, enabled, updated_by)
VALUES
    ('CLICKHOUSE_ADS_MODEL_SIGNAL_ACTIVE_1M', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_DQ_EVENT_QUARANTINE', 90, 'zstd', 1, '02:00-04:00', 1, 0);
