-- 防止并发摄取为同一租户、用户和指纹创建多条活跃预警。
-- 已解除记录映射为空值，后续同类事件仍可创建新的活跃记录。
ALTER TABLE alert_records
    ADD COLUMN active_dedup_key VARCHAR(256) GENERATED ALWAYS AS (
        CASE WHEN lifecycle_status IN ('OPEN', 'ACKED') AND fingerprint IS NOT NULL
             THEN CONCAT(COALESCE(tenant_id, 0), '|', COALESCE(user_id, 0), '|', fingerprint)
        END
    ) STORED COMMENT '活跃预警去重唯一键';

-- 建立唯一索引前收敛历史重复数据：保留 id 最大的活跃记录作为主记录，
-- 汇总去重次数和时间范围；其余记录保留审计数据但转为已解除状态。
DROP TEMPORARY TABLE IF EXISTS tmp_alert_active_dedup;
CREATE TEMPORARY TABLE tmp_alert_active_dedup AS
SELECT
    active_dedup_key,
    MAX(id) AS keeper_id,
    SUM(GREATEST(COALESCE(dedup_count, 1), 1)) AS merged_dedup_count,
    MIN(COALESCE(first_seen_at, trigger_time)) AS merged_first_seen_at,
    MAX(COALESCE(last_seen_at, trigger_time)) AS merged_last_seen_at,
    MAX(CASE severity
        WHEN 'CRITICAL' THEN 4
        WHEN 'HIGH' THEN 3
        WHEN 'MEDIUM' THEN 2
        ELSE 1
    END) AS merged_severity_rank
FROM alert_records
WHERE active_dedup_key IS NOT NULL
GROUP BY active_dedup_key
HAVING COUNT(*) > 1;

UPDATE alert_records AS keeper
JOIN tmp_alert_active_dedup AS duplicate_group
  ON keeper.id = duplicate_group.keeper_id
SET keeper.dedup_count = duplicate_group.merged_dedup_count,
    keeper.first_seen_at = duplicate_group.merged_first_seen_at,
    keeper.last_seen_at = duplicate_group.merged_last_seen_at,
    keeper.metadata = JSON_SET(
        COALESCE(keeper.metadata, JSON_OBJECT()),
        '$.dedupCount',
        duplicate_group.merged_dedup_count
    ),
    keeper.severity = CASE duplicate_group.merged_severity_rank
        WHEN 4 THEN 'CRITICAL'
        WHEN 3 THEN 'HIGH'
        WHEN 2 THEN 'MEDIUM'
        ELSE 'LOW'
    END,
    keeper.updated_at = CURRENT_TIMESTAMP;

UPDATE alert_records AS duplicate_record
JOIN tmp_alert_active_dedup AS duplicate_group
  ON duplicate_record.active_dedup_key = duplicate_group.active_dedup_key
 AND duplicate_record.id <> duplicate_group.keeper_id
SET duplicate_record.lifecycle_status = 'RESOLVED',
    duplicate_record.resolved_at = COALESCE(duplicate_record.resolved_at, CURRENT_TIMESTAMP),
    duplicate_record.updated_at = CURRENT_TIMESTAMP;

DROP TEMPORARY TABLE IF EXISTS tmp_alert_active_dedup;

ALTER TABLE alert_records
    ADD UNIQUE KEY uk_alert_active_dedup (active_dedup_key);
