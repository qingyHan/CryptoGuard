-- FR-48：DqMetricsScheduler 曾在 Redis 无评分时写入「avg_score=0、缺失率=0、异常率=0、覆盖率=1」
-- 的伪满分行，趋势图把未测量的分钟显示为满覆盖。修复后未测量的分钟不再写行；这里删除历史遗留的
-- 伪造行。三项同时为 0 只可能来自该兜底（真实评分均值为 0 时缺失率或异常率不可能同时为 0），
-- 条件不匹配时 mutation 不改动任何数据，可重复执行。

ALTER TABLE ads_dq_metrics_1m DELETE
WHERE avg_score = 0 AND missing_rate = 0 AND outlier_rate = 0
SETTINGS mutations_sync = 1;
