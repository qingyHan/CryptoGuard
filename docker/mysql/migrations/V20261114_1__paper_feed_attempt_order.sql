-- 调度顺序独立于业务推进，避免永久失败的账户占满每轮限额。
ALTER TABLE paper_trading_position
    ADD COLUMN last_feed_attempt_at DATETIME(3) NULL,
    ADD INDEX idx_paper_feed_attempt (feed_mode, status, last_feed_attempt_at, id);
