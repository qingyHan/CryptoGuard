-- 数据质量及其他非价格告警可以没有报价；NULL 表示未知，零仍是真实数值。
ALTER TABLE alert_records MODIFY COLUMN current_price DECIMAL(18, 8) NULL COMMENT '当前价格；未知时为空';
