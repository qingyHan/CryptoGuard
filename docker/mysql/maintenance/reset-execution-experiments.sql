-- 仅在执行口径切换时人工运行：先停 API 写入、自动推进和回测工作线程，等待在途请求结束。
-- 使用遇错即停止的批处理，不使用 --force；错误时连接关闭会回滚尚未提交的删除。
-- 仅重置回测／模拟盘实验数据，保留身份、授权、配置、行情和数据库迁移记录。
SELECT 'before' AS reset_stage, 'paper_trading_trade' AS table_name, COUNT(*) AS row_count FROM paper_trading_trade
UNION ALL SELECT 'before', 'paper_trading_position', COUNT(*) FROM paper_trading_position
UNION ALL SELECT 'before', 'backtest_jobs', COUNT(*) FROM backtest_jobs
UNION ALL SELECT 'before', 'backtest_run_tags', COUNT(*) FROM backtest_run_tags
UNION ALL SELECT 'before', 'backtest_runs', COUNT(*) FROM backtest_runs;

START TRANSACTION;
DELETE FROM paper_trading_trade;
DELETE FROM paper_trading_position;
DELETE FROM backtest_jobs;
DELETE FROM backtest_run_tags;
DELETE FROM backtest_runs;
COMMIT;

SELECT 'after' AS reset_stage, 'paper_trading_trade' AS table_name, COUNT(*) AS row_count FROM paper_trading_trade
UNION ALL SELECT 'after', 'paper_trading_position', COUNT(*) FROM paper_trading_position
UNION ALL SELECT 'after', 'backtest_jobs', COUNT(*) FROM backtest_jobs
UNION ALL SELECT 'after', 'backtest_run_tags', COUNT(*) FROM backtest_run_tags
UNION ALL SELECT 'after', 'backtest_runs', COUNT(*) FROM backtest_runs;
