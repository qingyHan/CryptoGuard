-- 显式固定对象创建时的连接字符集，消除新建库与旧库接管的会话默认值差异。
-- 仅重建视图/过程定义；保留当前迁移主体和 schema 级 EXECUTE 授权，不执行清理过程。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE OR REPLACE
    DEFINER = CURRENT_USER
    SQL SECURITY DEFINER
VIEW v_unread_alerts_summary AS
SELECT
    symbol,
    alert_type,
    severity,
    COUNT(*) AS count,
    MAX(trigger_time) AS latest_trigger_time
FROM alert_records
WHERE is_read = 0
GROUP BY
    symbol,
    alert_type,
    severity
ORDER BY latest_trigger_time DESC;

DELIMITER //

DROP PROCEDURE IF EXISTS sp_cleanup_old_alerts //
CREATE DEFINER = CURRENT_USER PROCEDURE sp_cleanup_old_alerts(IN days INT)
SQL SECURITY DEFINER
BEGIN
    IF days IS NULL OR days < 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'days must be a positive integer';
    END IF;

    DELETE FROM alert_records
    WHERE created_at < DATE_SUB(NOW(), INTERVAL days DAY);

    SELECT CONCAT('Deleted alerts older than ', days, ' days') AS result;
END //

DROP PROCEDURE IF EXISTS sp_cleanup_storage_data //
CREATE DEFINER = CURRENT_USER PROCEDURE sp_cleanup_storage_data(
    IN p_alert_days INT,
    IN p_audit_days INT,
    IN p_backtest_days INT
)
SQL SECURITY DEFINER
BEGIN
    IF p_alert_days IS NULL OR p_alert_days < 1
        OR p_audit_days IS NULL OR p_audit_days < 1
        OR p_backtest_days IS NULL OR p_backtest_days < 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'all retention days must be positive integers';
    END IF;

    DELETE FROM alert_records
    WHERE created_at < DATE_SUB(NOW(), INTERVAL p_alert_days DAY);

    DELETE FROM api_audit_logs
    WHERE created_at < DATE_SUB(NOW(), INTERVAL p_audit_days DAY);

    DELETE FROM backtest_runs
    WHERE created_at < DATE_SUB(NOW(), INTERVAL p_backtest_days DAY);

    SELECT CONCAT(
        'cleanup finished: alert=', p_alert_days,
        ',audit=', p_audit_days,
        ',backtest=', p_backtest_days
    ) AS result;
END //

DELIMITER ;
