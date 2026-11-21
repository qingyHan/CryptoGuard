-- 已应用的基线不可修改；通过前向迁移对齐隔离事件保留期。
ALTER TABLE ads_dq_event_quarantine
    MODIFY TTL quarantined_at + INTERVAL 90 DAY;
