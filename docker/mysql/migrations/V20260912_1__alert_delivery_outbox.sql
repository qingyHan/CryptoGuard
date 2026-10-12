-- 通知意图与告警在同一事务提交；投递失败保留载荷并按时间重试。
ALTER TABLE alert_notification_deliveries
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at DATETIME(3) NULL,
    ADD INDEX idx_notification_dispatch (notification_type, delivery_status, next_attempt_at, id);

-- 输入事件去重与业务指纹聚合是不同边界，防止 Kafka 重放增加次数或重复升级。
CREATE TABLE alert_ingestion_receipts (
    event_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    alert_record_id BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_alert_receipt_record (alert_record_id)
) ENGINE=InnoDB;
