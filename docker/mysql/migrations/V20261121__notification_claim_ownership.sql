-- 认领身份与重试期限分开表达，过期执行者不得覆盖接管者的结果。
ALTER TABLE alert_notification_deliveries
    ADD COLUMN claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL;
