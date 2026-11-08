-- C-09：通知投递死信与保留策略。投递的保留按 (delivery_status, created_at) 删除，已有索引
-- idx_alert_notification_status 覆盖；输入事件回执按 created_at 过期，补一条索引。可重复执行。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

SET @receipt_index_exists = (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'alert_ingestion_receipts'
      AND INDEX_NAME = 'idx_alert_receipt_created'
);
SET @ddl = IF(@receipt_index_exists = 0,
    'ALTER TABLE alert_ingestion_receipts ADD INDEX idx_alert_receipt_created (created_at)',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
