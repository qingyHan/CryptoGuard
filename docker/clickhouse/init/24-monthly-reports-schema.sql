-- [F-K4] 月度个人复盘报告表
CREATE TABLE IF NOT EXISTS crypto_data.user_monthly_reports (
    report_id String,
    user_id Int64,
    year_month String,          -- "2026-05"
    content String,
    cognitive_score Float32,    -- 用户认知得分
    verdict_accuracy Float32,   -- 30 分钟后的决策胜率
    created_at DateTime DEFAULT now()
) ENGINE = ReplacingMergeTree(created_at)
ORDER BY (user_id, year_month);
