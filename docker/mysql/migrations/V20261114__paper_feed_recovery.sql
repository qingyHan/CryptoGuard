-- 保留未知历史；恢复进度与成交的实际计算时刻由新的联合提交路径维护。
ALTER TABLE paper_trading_position
    ADD COLUMN feed_progress_json TEXT NULL;

ALTER TABLE paper_trading_trade
    ADD COLUMN calculation_mode VARCHAR(24) NULL,
    ADD COLUMN calculated_at_ms BIGINT NULL;
