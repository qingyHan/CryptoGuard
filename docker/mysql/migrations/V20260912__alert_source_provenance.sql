-- 来源缺失必须保持未知。历史记录缺乏可证明的原始来源，不能批量猜测并改写。
ALTER TABLE alert_records
    ALTER COLUMN source_exchange SET DEFAULT 'unknown';
