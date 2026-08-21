-- Normalize persistent schema object ownership after the immutable baseline cutover.
-- Both clean and explicitly adopted databases execute this migration as the dedicated DDL principal.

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
