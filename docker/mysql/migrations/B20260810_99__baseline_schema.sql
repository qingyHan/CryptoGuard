-- ========================================
-- 加密货币异常交易实时预警系统 - MySQL初始化脚本
-- ========================================

-- 设置客户端字符集，确保中文正确显示
SET NAMES utf8mb4;
SET CHARACTER SET utf8mb4;

CREATE DATABASE IF NOT EXISTS crypto_analysis DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE crypto_analysis;

-- 设置当前会话字符集
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ========================================
-- 1. 预警记录表
-- ========================================
CREATE TABLE IF NOT EXISTS alert_records (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    alert_id VARCHAR(64) NOT NULL UNIQUE COMMENT '预警唯一标识',
    alert_type VARCHAR(32) NOT NULL COMMENT '预警类型',
    symbol VARCHAR(20) NOT NULL COMMENT '交易对',
    severity ENUM(
        'LOW',
        'MEDIUM',
        'HIGH',
        'CRITICAL'
    ) NOT NULL COMMENT '严重程度',
    trigger_time DATETIME(3) NOT NULL COMMENT '触发时间',
    current_price DECIMAL(18, 8) NOT NULL COMMENT '当前价格',
    change_percent DECIMAL(8, 4) COMMENT '涨跌幅百分比',
    message TEXT NOT NULL COMMENT '预警消息',
    metadata JSON COMMENT '元数据',
    strategy_id BIGINT COMMENT '关联的策略ID',
    lifecycle_status VARCHAR(16) DEFAULT 'OPEN' COMMENT '生命周期状态',
    fingerprint CHAR(64) COMMENT '预警去重指纹',
    dedup_count INT DEFAULT 1 COMMENT '同一指纹聚合次数',
    first_seen_at DATETIME(3) COMMENT '首次出现时间',
    last_seen_at DATETIME(3) COMMENT '最近出现时间',
    resolved_at DATETIME(3) COMMENT '解除时间',
    suppressed_until DATETIME(3) COMMENT '降噪窗口截止时间',
    routing_channel VARCHAR(32) DEFAULT 'realtime' COMMENT '路由通道',
    is_read TINYINT(1) DEFAULT 0 COMMENT '是否已读',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_symbol_time (symbol, trigger_time),
    INDEX idx_alert_type (alert_type),
    INDEX idx_trigger_time (trigger_time),
    INDEX idx_is_read (is_read),
    INDEX idx_severity (severity),
    INDEX idx_strategy_id (strategy_id),
    INDEX idx_alert_lifecycle (lifecycle_status, last_seen_at),
    INDEX idx_alert_fingerprint (fingerprint, lifecycle_status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '预警记录表';

-- ========================================
-- 2. 策略配置表
-- ========================================
CREATE TABLE IF NOT EXISTS strategy_config (
    id INT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    strategy_name VARCHAR(100) NOT NULL COMMENT '策略名称',
    strategy_type VARCHAR(32) NOT NULL COMMENT '策略类型',
    symbols VARCHAR(200) NOT NULL COMMENT '交易对(逗号分隔多个,*表示全部)',
    enabled TINYINT(1) DEFAULT 1 COMMENT '是否启用',
    parameters JSON NOT NULL COMMENT '策略参数',
    trigger_count BIGINT DEFAULT 0 COMMENT '触发次数',
    last_trigger_time DATETIME COMMENT '最后触发时间',
    description VARCHAR(500) COMMENT '描述',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_symbols (symbols),
    INDEX idx_enabled (enabled),
    INDEX idx_strategy_type (strategy_type)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '策略配置表';

-- ========================================
-- 3. 交易对配置表
-- ========================================
CREATE TABLE IF NOT EXISTS symbol_config (
    id INT PRIMARY KEY AUTO_INCREMENT,
    symbol VARCHAR(20) NOT NULL UNIQUE COMMENT '交易对',
    base_currency VARCHAR(10) NOT NULL COMMENT '基础货币',
    quote_currency VARCHAR(10) NOT NULL COMMENT '报价货币',
    display_name VARCHAR(50) COMMENT '显示名称',
    is_active TINYINT(1) DEFAULT 1 COMMENT '是否激活',
    collect_enabled TINYINT(1) DEFAULT 1 COMMENT '是否采集数据',
    min_price DECIMAL(18, 8) COMMENT '最小价格',
    max_price DECIMAL(18, 8) COMMENT '最大价格',
    price_precision INT DEFAULT 2 COMMENT '价格精度',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_active (is_active),
    INDEX idx_collect_enabled (collect_enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '交易对配置表';

-- ========================================
-- 3.1 交易所符号映射中心（instrument_dim）
-- ========================================
CREATE TABLE IF NOT EXISTS instrument_dim (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    exchange VARCHAR(20) NOT NULL COMMENT '交易所',
    source_symbol VARCHAR(32) NOT NULL COMMENT '交易所原始symbol',
    std_symbol VARCHAR(32) NOT NULL COMMENT '标准化symbol',
    base_currency VARCHAR(16) COMMENT '基础币种',
    quote_currency VARCHAR(16) COMMENT '计价币种',
    status TINYINT(1) DEFAULT 1 COMMENT '状态',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_exchange_symbol (exchange, source_symbol),
    INDEX idx_std_symbol (std_symbol),
    INDEX idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '交易所符号映射中心';

-- ========================================
-- 4. 工程化扩展字段（兼容迁移）
-- ========================================
DROP PROCEDURE IF EXISTS sp_add_column_if_missing;
DROP PROCEDURE IF EXISTS sp_add_index_if_missing;

DELIMITER //
CREATE PROCEDURE sp_add_column_if_missing(
    IN p_table_name VARCHAR(64),
    IN p_column_name VARCHAR(64),
    IN p_column_definition TEXT
)
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = p_table_name
          AND COLUMN_NAME = p_column_name
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table_name, '` ADD COLUMN ', p_column_definition);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END //

CREATE PROCEDURE sp_add_index_if_missing(
    IN p_table_name VARCHAR(64),
    IN p_index_name VARCHAR(64),
    IN p_index_definition TEXT
)
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = p_table_name
          AND INDEX_NAME = p_index_name
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table_name, '` ADD ', p_index_definition);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END //
DELIMITER ;

CALL sp_add_column_if_missing('strategy_config', 'tenant_id', '`tenant_id` BIGINT DEFAULT 1 COMMENT ''租户ID''');
CALL sp_add_column_if_missing('strategy_config', 'user_id', '`user_id` BIGINT COMMENT ''用户ID''');
CALL sp_add_column_if_missing('strategy_config', 'user_id_norm', '`user_id_norm` BIGINT GENERATED ALWAYS AS (IFNULL(user_id, 0)) STORED COMMENT ''用户ID归一化(空值=0)''');
CALL sp_add_column_if_missing('strategy_config', 'visibility', '`visibility` VARCHAR(16) DEFAULT ''PRIVATE'' COMMENT ''可见性''');
CALL sp_add_column_if_missing('strategy_config', 'version', '`version` INT DEFAULT 1 COMMENT ''版本号''');
CALL sp_add_column_if_missing('strategy_config', 'is_deleted', '`is_deleted` TINYINT(1) DEFAULT 0 COMMENT ''逻辑删除''');
CALL sp_add_index_if_missing('strategy_config', 'idx_tenant_user', 'INDEX `idx_tenant_user` (`tenant_id`, `user_id`)');
CALL sp_add_index_if_missing('strategy_config', 'idx_visibility', 'INDEX `idx_visibility` (`visibility`)');

CALL sp_add_column_if_missing('alert_records', 'tenant_id', '`tenant_id` BIGINT COMMENT ''租户ID''');
CALL sp_add_column_if_missing('alert_records', 'user_id', '`user_id` BIGINT COMMENT ''用户ID''');
CALL sp_add_column_if_missing('alert_records', 'source_exchange', '`source_exchange` VARCHAR(20) DEFAULT ''okx'' COMMENT ''来源交易所''');
CALL sp_add_column_if_missing('alert_records', 'dq_score', '`dq_score` DECIMAL(5,4) DEFAULT 1.0000 COMMENT ''数据质量分''');
CALL sp_add_column_if_missing('alert_records', 'lifecycle_status', '`lifecycle_status` VARCHAR(16) DEFAULT ''OPEN'' COMMENT ''生命周期状态''');
CALL sp_add_column_if_missing('alert_records', 'fingerprint', '`fingerprint` CHAR(64) COMMENT ''预警去重指纹''');
CALL sp_add_column_if_missing('alert_records', 'dedup_count', '`dedup_count` INT DEFAULT 1 COMMENT ''同一指纹聚合次数''');
CALL sp_add_column_if_missing('alert_records', 'first_seen_at', '`first_seen_at` DATETIME(3) COMMENT ''首次出现时间''');
CALL sp_add_column_if_missing('alert_records', 'last_seen_at', '`last_seen_at` DATETIME(3) COMMENT ''最近出现时间''');
CALL sp_add_column_if_missing('alert_records', 'resolved_at', '`resolved_at` DATETIME(3) COMMENT ''解除时间''');
CALL sp_add_column_if_missing('alert_records', 'suppressed_until', '`suppressed_until` DATETIME(3) COMMENT ''降噪窗口截止时间''');
CALL sp_add_column_if_missing('alert_records', 'routing_channel', '`routing_channel` VARCHAR(32) DEFAULT ''realtime'' COMMENT ''路由通道''');
CALL sp_add_index_if_missing('alert_records', 'idx_tenant_user', 'INDEX `idx_tenant_user` (`tenant_id`, `user_id`)');
CALL sp_add_index_if_missing('alert_records', 'idx_alert_lifecycle', 'INDEX `idx_alert_lifecycle` (`lifecycle_status`, `last_seen_at`)');
CALL sp_add_index_if_missing('alert_records', 'idx_alert_fingerprint', 'INDEX `idx_alert_fingerprint` (`fingerprint`, `lifecycle_status`)');

CALL sp_add_column_if_missing('symbol_config', 'exchange', '`exchange` VARCHAR(20) DEFAULT ''okx'' COMMENT ''交易所''');
CALL sp_add_column_if_missing('symbol_config', 'source_symbol', '`source_symbol` VARCHAR(32) COMMENT ''交易所原始symbol''');
CALL sp_add_column_if_missing('symbol_config', 'std_symbol', '`std_symbol` VARCHAR(32) COMMENT ''标准化symbol''');
CALL sp_add_column_if_missing('symbol_config', 'status', '`status` TINYINT(1) DEFAULT 1 COMMENT ''状态''');
CALL sp_add_index_if_missing('symbol_config', 'idx_exchange_symbol', 'INDEX `idx_exchange_symbol` (`exchange`, `source_symbol`)');
CALL sp_add_index_if_missing('symbol_config', 'idx_std_symbol', 'INDEX `idx_std_symbol` (`std_symbol`)');
-- ========================================
-- 5. 认证与租户模型
-- ========================================
CREATE TABLE IF NOT EXISTS tenants (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_code VARCHAR(64) NOT NULL UNIQUE COMMENT '租户编码',
    tenant_name VARCHAR(128) NOT NULL COMMENT '租户名称',
    status TINYINT(1) DEFAULT 1 COMMENT '状态',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '租户表';

CREATE TABLE IF NOT EXISTS users (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    username VARCHAR(64) NOT NULL UNIQUE COMMENT '用户名',
    password_hash VARCHAR(255) NOT NULL COMMENT '密码哈希',
    display_name VARCHAR(128) COMMENT '显示名',
    email VARCHAR(128) COMMENT '邮箱',
    status TINYINT(1) DEFAULT 1 COMMENT '状态',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_tenant_id (tenant_id),
    INDEX idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户表';

CREATE TABLE IF NOT EXISTS roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    role_code VARCHAR(64) NOT NULL UNIQUE COMMENT '角色编码',
    role_name VARCHAR(128) NOT NULL COMMENT '角色名称',
    description VARCHAR(255) COMMENT '描述',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '角色表';

CREATE TABLE IF NOT EXISTS user_roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    user_id BIGINT NOT NULL COMMENT '用户ID',
    role_id BIGINT NOT NULL COMMENT '角色ID',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_user_role (user_id, role_id),
    INDEX idx_role_id (role_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户角色关联';

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    user_id BIGINT NOT NULL COMMENT '用户ID',
    token VARCHAR(128) NOT NULL COMMENT 'Refresh Token SHA-256 hash',
    expires_at DATETIME NOT NULL COMMENT '过期时间',
    revoked TINYINT(1) DEFAULT 0 COMMENT '是否吊销',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_user_id (user_id),
    INDEX idx_expires_at (expires_at),
    UNIQUE INDEX uk_token (token)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '刷新令牌';

CREATE TABLE IF NOT EXISTS user_symbol_preferences (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT NOT NULL COMMENT '用户ID',
    symbol VARCHAR(32) NOT NULL COMMENT '交易对',
    sort_order INT DEFAULT 0 COMMENT '排序',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_tenant_user_symbol (tenant_id, user_id, symbol),
    INDEX idx_tenant_user_sort (tenant_id, user_id, sort_order)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户交易对偏好';

CREATE TABLE IF NOT EXISTS alert_notification_deliveries (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT COMMENT '用户ID',
    username VARCHAR(64) COMMENT '用户名',
    alert_record_id BIGINT COMMENT '预警记录ID',
    alert_id VARCHAR(64) COMMENT '预警唯一标识',
    symbol VARCHAR(32) COMMENT '交易对',
    severity VARCHAR(16) COMMENT '严重程度',
    channel VARCHAR(32) NOT NULL COMMENT '通知渠道',
    delivery_status VARCHAR(16) NOT NULL COMMENT '送达状态',
    routing_reason VARCHAR(64) COMMENT '路由原因',
    notification_type VARCHAR(32) DEFAULT 'ALERT' COMMENT '通知类型',
    payload_json JSON COMMENT '可重试的外送载荷',
    idempotency_key VARCHAR(128) COMMENT '通知幂等键',
    window_start DATETIME(3) COMMENT '聚合窗口开始时间',
    window_end DATETIME(3) COMMENT '聚合窗口结束时间',
    delivered_at DATETIME(3) COMMENT '送达时间',
    read_at DATETIME(3) COMMENT '阅读时间',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_alert_notification_user (tenant_id, user_id, created_at),
    INDEX idx_alert_notification_alert (alert_record_id),
    INDEX idx_alert_notification_status (delivery_status, created_at),
    UNIQUE KEY uk_alert_notification_idempotency (tenant_id, user_id, channel, idempotency_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '预警通知送达记录';

CALL sp_add_column_if_missing('alert_notification_deliveries', 'notification_type', '`notification_type` VARCHAR(32) DEFAULT ''ALERT'' COMMENT ''通知类型''');
CALL sp_add_column_if_missing('alert_notification_deliveries', 'payload_json', '`payload_json` JSON COMMENT ''可重试的外送载荷''');
CALL sp_add_column_if_missing('alert_notification_deliveries', 'idempotency_key', '`idempotency_key` VARCHAR(128) COMMENT ''通知幂等键''');
CALL sp_add_column_if_missing('alert_notification_deliveries', 'window_start', '`window_start` DATETIME(3) COMMENT ''聚合窗口开始时间''');
CALL sp_add_column_if_missing('alert_notification_deliveries', 'window_end', '`window_end` DATETIME(3) COMMENT ''聚合窗口结束时间''');
CALL sp_add_index_if_missing('alert_notification_deliveries', 'uk_alert_notification_idempotency', 'UNIQUE INDEX `uk_alert_notification_idempotency` (`tenant_id`, `user_id`, `channel`, `idempotency_key`)');

CREATE TABLE IF NOT EXISTS alert_notification_rules (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT COMMENT '用户ID；为空表示租户级规则',
    name VARCHAR(128) NOT NULL COMMENT '规则名称',
    symbol_pattern VARCHAR(64) DEFAULT '*' COMMENT '交易对匹配，支持*通配',
    severity_min VARCHAR(16) DEFAULT 'HIGH' COMMENT '最低触发严重度',
    channel VARCHAR(32) NOT NULL COMMENT '通知渠道',
    enabled TINYINT(1) DEFAULT 1 COMMENT '是否启用',
    quiet_hours_muted TINYINT(1) DEFAULT 1 COMMENT '是否遵循静默时段',
    max_per_hour INT DEFAULT 60 COMMENT '每小时最大路由次数',
    routing_reason VARCHAR(64) DEFAULT 'RULE_MATCHED' COMMENT '路由原因',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_alert_rule_scope_name (tenant_id, user_id, name),
    INDEX idx_alert_rule_scope (tenant_id, user_id, enabled),
    INDEX idx_alert_rule_channel (channel, enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '预警通知路由规则';

CREATE TABLE IF NOT EXISTS risk_execution_configs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT COMMENT '用户ID；为空表示租户级默认',
    symbol VARCHAR(32) DEFAULT '*' COMMENT '交易对；*表示默认',
    risk_pct DECIMAL(8, 4) DEFAULT 1.0000 COMMENT '单笔风险比例%',
    account_equity DECIMAL(20, 8) DEFAULT 10000.00000000 COMMENT '默认账户权益',
    exposure_warn_pct DECIMAL(8, 4) DEFAULT 50.0000 COMMENT '组合风险告警比例%',
    exposure_limit_pct DECIMAL(8, 4) DEFAULT 65.0000 COMMENT '组合风险阻断比例%',
    account_provider VARCHAR(64) DEFAULT 'CONFIG_FALLBACK' COMMENT '账户适配器名称',
    config_version VARCHAR(64) DEFAULT 'risk-default-v1' COMMENT '配置版本',
    enabled TINYINT(1) DEFAULT 1 COMMENT '是否启用',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_risk_execution_scope (tenant_id, user_id, symbol),
    INDEX idx_risk_execution_enabled (tenant_id, user_id, enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '实时风控执行配置';

-- ========================================
-- 6. 回测与审计模型
-- ========================================
CREATE TABLE IF NOT EXISTS backtest_runs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    run_id VARCHAR(64) NOT NULL UNIQUE COMMENT '回测运行ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT NOT NULL COMMENT '用户ID',
    strategy_type VARCHAR(64) NOT NULL COMMENT '策略类型',
    symbol VARCHAR(32) NOT NULL COMMENT '交易对',
    interval_val VARCHAR(16) NOT NULL COMMENT '周期',
    start_time DATETIME NOT NULL COMMENT '开始时间',
    end_time DATETIME NOT NULL COMMENT '结束时间',
    initial_cash DECIMAL(20, 8) NOT NULL COMMENT '初始资金',
    final_cash DECIMAL(20, 8) COMMENT '最终资金',
    total_return DECIMAL(12, 6) COMMENT '收益率%',
    max_drawdown DECIMAL(12, 6) COMMENT '最大回撤%',
    sharpe_ratio DECIMAL(12, 6) COMMENT '夏普',
    params_json TEXT COMMENT '回测参数快照(JSON)',
    data_snapshot TEXT COMMENT '数据快照元信息(JSON)',
    result_json MEDIUMTEXT COMMENT '完整回测结果(JSON)',
    code_version VARCHAR(64) COMMENT '代码版本',
    status VARCHAR(32) DEFAULT 'SUCCESS' COMMENT '状态',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_tenant_user (tenant_id, user_id),
    INDEX idx_created_at (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '回测运行记录';

CALL sp_add_column_if_missing('backtest_runs', 'result_json', '`result_json` MEDIUMTEXT COMMENT ''完整回测结果(JSON)''');

CREATE TABLE IF NOT EXISTS backtest_run_tags (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    run_id VARCHAR(64) NOT NULL COMMENT '回测运行ID',
    tag_key VARCHAR(64) NOT NULL COMMENT '标签键',
    tag_value VARCHAR(255) NOT NULL COMMENT '标签值',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_run_id (run_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '回测运行标签';

CREATE TABLE IF NOT EXISTS paper_trading_position (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    account_id VARCHAR(64) NOT NULL UNIQUE COMMENT '模拟盘账户ID',
    tenant_id BIGINT NOT NULL COMMENT '租户ID',
    user_id BIGINT COMMENT '用户ID',
    symbol VARCHAR(32) NOT NULL COMMENT '交易对',
    strategy_type VARCHAR(64) NOT NULL COMMENT '策略类型',
    status VARCHAR(32) DEFAULT 'RUNNING' COMMENT '状态',
    initial_cash DECIMAL(20, 8) NOT NULL COMMENT '初始资金',
    trade_count INT DEFAULT 0 COMMENT '已持久化成交数',
    feed_mode VARCHAR(32) COMMENT '喂数模式: REALTIME/MANUAL_DEBUG',
    `interval` VARCHAR(16) COMMENT '实时Bar周期',
    last_bar_timestamp BIGINT COMMENT '最后处理Bar时间戳(ms)',
    last_signal VARCHAR(16) COMMENT '最后实际应用信号: BUY/SELL/HOLD',
    signal_source VARCHAR(32) COMMENT '信号来源: MANUAL/STRATEGY/MODEL/SYSTEM',
    data_source VARCHAR(32) COMMENT '行情来源: REALTIME_KLINE/FUSED_TICKER/MANUAL',
    data_freshness_ms BIGINT COMMENT '喂数时数据新鲜度(ms)',
    source_backtest_run_id VARCHAR(64) COMMENT '创建来源回测运行ID',
    source_data_version VARCHAR(128) COMMENT '来源回测数据版本',
    source_code_version VARCHAR(128) COMMENT '来源回测构建版本',
    source_owner_key VARCHAR(80) COMMENT '来源账户规范化归属键',
    params_json TEXT COMMENT '模拟盘参数快照(JSON)',
    engine_state_json MEDIUMTEXT COMMENT 'BacktestTradingEngine恢复状态(JSON)',
    result_json MEDIUMTEXT COMMENT '当前绩效结果(JSON)',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_paper_source_owner_run (tenant_id, source_owner_key, source_backtest_run_id),
    INDEX idx_paper_tenant_user (tenant_id, user_id),
    INDEX idx_paper_symbol_status (symbol, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '模拟盘账户与持仓状态';

CALL sp_add_column_if_missing('paper_trading_position', 'feed_mode', '`feed_mode` VARCHAR(32) COMMENT ''喂数模式: REALTIME/MANUAL_DEBUG''');
CALL sp_add_column_if_missing('paper_trading_position', 'interval', '`interval` VARCHAR(16) COMMENT ''实时Bar周期''');
CALL sp_add_column_if_missing('paper_trading_position', 'last_bar_timestamp', '`last_bar_timestamp` BIGINT COMMENT ''最后处理Bar时间戳(ms)''');
CALL sp_add_column_if_missing('paper_trading_position', 'last_signal', '`last_signal` VARCHAR(16) COMMENT ''最后实际应用信号: BUY/SELL/HOLD''');
CALL sp_add_column_if_missing('paper_trading_position', 'signal_source', '`signal_source` VARCHAR(32) COMMENT ''信号来源: MANUAL/STRATEGY/MODEL/SYSTEM''');
CALL sp_add_column_if_missing('paper_trading_position', 'data_source', '`data_source` VARCHAR(32) COMMENT ''行情来源: REALTIME_KLINE/FUSED_TICKER/MANUAL''');
CALL sp_add_column_if_missing('paper_trading_position', 'data_freshness_ms', '`data_freshness_ms` BIGINT COMMENT ''喂数时数据新鲜度(ms)''');
CALL sp_add_column_if_missing('paper_trading_position', 'source_backtest_run_id', '`source_backtest_run_id` VARCHAR(64) COMMENT ''创建来源回测运行ID''');
CALL sp_add_column_if_missing('paper_trading_position', 'source_data_version', '`source_data_version` VARCHAR(128) COMMENT ''来源回测数据版本''');
CALL sp_add_column_if_missing('paper_trading_position', 'source_code_version', '`source_code_version` VARCHAR(128) COMMENT ''来源回测构建版本''');
CALL sp_add_column_if_missing('paper_trading_position', 'source_owner_key', '`source_owner_key` VARCHAR(80) COMMENT ''来源账户规范化归属键''');
UPDATE paper_trading_position
SET source_owner_key = CASE
    WHEN user_id IS NULL THEN 'SYSTEM'
    ELSE CONCAT('USER:', user_id)
END
WHERE source_backtest_run_id IS NOT NULL
  AND source_backtest_run_id <> ''
  AND (source_owner_key IS NULL OR source_owner_key = '');
CALL sp_add_index_if_missing('paper_trading_position', 'uk_paper_source_owner_run', 'UNIQUE KEY `uk_paper_source_owner_run` (`tenant_id`, `source_owner_key`, `source_backtest_run_id`)');

CREATE TABLE IF NOT EXISTS paper_trading_trade (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    account_id VARCHAR(64) NOT NULL COMMENT '模拟盘账户ID',
    trade_index INT NOT NULL COMMENT '账户内成交序号',
    timestamp_ms BIGINT NOT NULL COMMENT '成交时间戳(ms)',
    type VARCHAR(16) NOT NULL COMMENT 'BUY/SELL',
    price DECIMAL(28, 12) NOT NULL COMMENT '成交价',
    quantity DECIMAL(28, 12) NOT NULL COMMENT '成交数量',
    profit DECIMAL(28, 12) COMMENT '卖出盈亏',
    `signal` VARCHAR(128) COMMENT '触发信号',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_paper_trade_index (account_id, trade_index),
    INDEX idx_paper_trade_account (account_id, timestamp_ms)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '模拟盘成交明细';

CREATE TABLE IF NOT EXISTS api_audit_logs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    tenant_id BIGINT COMMENT '租户ID',
    user_id BIGINT COMMENT '用户ID',
    endpoint VARCHAR(255) NOT NULL COMMENT '接口路径',
    method VARCHAR(16) NOT NULL COMMENT 'HTTP方法',
    request_id VARCHAR(64) COMMENT '请求ID',
    client_ip VARCHAR(64) COMMENT '客户端IP',
    status_code INT COMMENT '响应状态码',
    duration_ms BIGINT COMMENT '耗时毫秒',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_tenant_user (tenant_id, user_id),
    INDEX idx_endpoint (endpoint),
    INDEX idx_created_at (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'API审计日志';

CREATE TABLE IF NOT EXISTS model_registry_entries (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    role VARCHAR(32) NOT NULL COMMENT '角色: baseline/canary/challenger',
    model_name VARCHAR(128) NOT NULL COMMENT '模型名称',
    model_version VARCHAR(128) NOT NULL COMMENT '模型版本',
    feature_version VARCHAR(128) NOT NULL COMMENT '特征版本',
    training_window VARCHAR(255) NOT NULL COMMENT '训练窗口',
    artifact_uri VARCHAR(512) NOT NULL COMMENT '模型产物URI',
    artifact_sha256 VARCHAR(128) NOT NULL COMMENT '模型产物指纹',
    training_dataset VARCHAR(512) NOT NULL COMMENT '训练数据集',
    metrics_json JSON COMMENT '训练/验证指标JSON',
    status VARCHAR(32) NOT NULL DEFAULT 'REGISTERED' COMMENT '状态',
    registered_by VARCHAR(64) DEFAULT 'system' COMMENT '登记人',
    promoted_at DATETIME(3) COMMENT '晋升时间',
    active_role VARCHAR(32) GENERATED ALWAYS AS (CASE WHEN UPPER(status) = 'ACTIVE' THEN LOWER(role) ELSE NULL END) STORED COMMENT 'ACTIVE角色唯一键',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_model_registry_role_version (role, model_name, model_version),
    UNIQUE KEY uk_model_registry_active_role (active_role),
    INDEX idx_model_registry_status (status, updated_at),
    INDEX idx_model_registry_model (model_name, model_version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '物理模型注册表';

CALL sp_add_column_if_missing('model_registry_entries', 'active_role', '`active_role` VARCHAR(32) GENERATED ALWAYS AS (CASE WHEN UPPER(`status`) = ''ACTIVE'' THEN LOWER(`role`) ELSE NULL END) STORED COMMENT ''ACTIVE角色唯一键''');

UPDATE model_registry_entries e
JOIN (
    SELECT LOWER(role) AS role_key, MAX(id) AS keep_id
    FROM model_registry_entries
    WHERE UPPER(status) = 'ACTIVE'
    GROUP BY LOWER(role)
) k ON LOWER(e.role) = k.role_key
SET e.status = 'RETIRED', e.updated_at = CURRENT_TIMESTAMP
WHERE UPPER(e.status) = 'ACTIVE'
  AND e.id <> k.keep_id;

CALL sp_add_index_if_missing('model_registry_entries', 'uk_model_registry_active_role', 'UNIQUE KEY `uk_model_registry_active_role` (`active_role`)');

CREATE TABLE IF NOT EXISTS model_registry_audits (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    model_registry_id BIGINT COMMENT '模型注册ID',
    model_name VARCHAR(128) NOT NULL COMMENT '模型名称',
    model_version VARCHAR(128) NOT NULL COMMENT '模型版本',
    change_type VARCHAR(64) NOT NULL COMMENT '变更类型',
    status VARCHAR(32) NOT NULL COMMENT '状态',
    artifact_uri VARCHAR(512) COMMENT '模型产物URI',
    artifact_sha256 VARCHAR(128) COMMENT '模型产物指纹',
    reason VARCHAR(512) COMMENT '变更原因',
    operator VARCHAR(64) DEFAULT 'system' COMMENT '操作人',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_model_registry_audit_model (model_name, model_version, created_at),
    INDEX idx_model_registry_audit_change (change_type, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '模型注册审计';

CREATE TABLE IF NOT EXISTS model_training_runs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    run_id VARCHAR(64) NOT NULL COMMENT '不可变训练运行ID',
    operator VARCHAR(64) NOT NULL COMMENT '人工发起人',
    status VARCHAR(32) NOT NULL COMMENT '运行状态: RUNNING/FAILED/REGISTERED_CANDIDATE',
    lease_token VARCHAR(64) COMMENT '当前训练 attempt fencing token',
    heartbeat_at DATETIME(3) COMMENT 'MySQL DB-time heartbeat',
    lease_expires_at DATETIME(3) COMMENT 'MySQL DB-time lease expiry',
    lifecycle_deadline_at DATETIME(3) NOT NULL COMMENT 'MySQL DB-time full lifecycle deadline',
    running_slot TINYINT GENERATED ALWAYS AS (
        CASE WHEN UPPER(status) = 'RUNNING' THEN 1 ELSE NULL END
    ) STORED COMMENT '全局单 RUNNING 槽位',
    request_json JSON NOT NULL COMMENT '受限请求快照',
    dataset_snapshot_json JSON COMMENT '经验证的数据集快照',
    training_dataset VARCHAR(512) COMMENT '真实标签数据集标识',
    training_window VARCHAR(255) COMMENT '可复现训练窗口',
    feature_version VARCHAR(128) COMMENT '特征版本',
    sample_count INT COMMENT '样本数',
    model_name VARCHAR(128) NOT NULL COMMENT '模型名称',
    model_version VARCHAR(128) NOT NULL COMMENT '模型版本',
    artifact_uri VARCHAR(512) COMMENT '受控产物路径',
    artifact_sha256 VARCHAR(128) COMMENT '产物哈希',
    scorecard_json JSON COMMENT '校验后的评分卡',
    failure_code VARCHAR(64) COMMENT '失败分类',
    failure_reason VARCHAR(512) COMMENT '失败原因',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    completed_at DATETIME(3) COMMENT '完成时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_model_training_run_id (run_id),
    UNIQUE KEY uk_model_training_running_slot (running_slot),
    INDEX idx_model_training_status (status, created_at),
    INDEX idx_model_training_lease (status, lease_expires_at),
    INDEX idx_model_training_model (model_name, model_version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '受控模型训练运行';

-- 既有数据卷升级：先补齐 nullable lease 字段，再通过 generated slot 让历史多 RUNNING
-- 在唯一键创建时显式失败，禁止迁移器静默选择所有者。
CALL sp_add_column_if_missing('model_training_runs', 'lease_token',
    '`lease_token` VARCHAR(64) NULL COMMENT ''当前训练 attempt fencing token'' AFTER `status`');
CALL sp_add_column_if_missing('model_training_runs', 'heartbeat_at',
    '`heartbeat_at` DATETIME(3) NULL COMMENT ''MySQL DB-time heartbeat'' AFTER `lease_token`');
CALL sp_add_column_if_missing('model_training_runs', 'lease_expires_at',
    '`lease_expires_at` DATETIME(3) NULL COMMENT ''MySQL DB-time lease expiry'' AFTER `heartbeat_at`');
CALL sp_add_column_if_missing('model_training_runs', 'lifecycle_deadline_at',
    '`lifecycle_deadline_at` DATETIME(3) NULL COMMENT ''MySQL DB-time full lifecycle deadline'' AFTER `lease_expires_at`');
CALL sp_add_column_if_missing('model_training_runs', 'running_slot',
    '`running_slot` TINYINT GENERATED ALWAYS AS (CASE WHEN UPPER(`status`) = ''RUNNING'' THEN 1 ELSE NULL END) STORED COMMENT ''全局单 RUNNING 槽位'' AFTER `lifecycle_deadline_at`');
CALL sp_add_index_if_missing('model_training_runs', 'uk_model_training_running_slot',
    'UNIQUE KEY `uk_model_training_running_slot` (`running_slot`)');
CALL sp_add_index_if_missing('model_training_runs', 'idx_model_training_lease',
    'INDEX `idx_model_training_lease` (`status`, `lease_expires_at`)');

CREATE TABLE IF NOT EXISTS model_shadow_comparisons (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    comparison_id VARCHAR(64) NOT NULL COMMENT '影子比较ID',
    training_run_id VARCHAR(64) NOT NULL COMMENT '已验证训练运行ID',
    baseline_model_name VARCHAR(128) NOT NULL COMMENT '基线模型名称',
    baseline_model_version VARCHAR(128) NOT NULL COMMENT '基线模型版本',
    candidate_model_name VARCHAR(128) NOT NULL COMMENT '候选模型名称',
    candidate_model_version VARCHAR(128) NOT NULL COMMENT '候选模型版本',
    feature_snapshot_ref VARCHAR(255) NOT NULL COMMENT '只读特征快照引用',
    coverage_count INT NOT NULL COMMENT '可比较快照数量',
    difference_rate DOUBLE NOT NULL COMMENT '预测差异率',
    failure_rate DOUBLE NOT NULL COMMENT '影子推断失败率',
    details_json JSON COMMENT '只读比较明细',
    operator VARCHAR(64) NOT NULL COMMENT '记录人',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_model_shadow_comparison_id (comparison_id),
    INDEX idx_model_shadow_training_run (training_run_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '模型只读影子比较';

-- ========================================
-- 7. 存储治理模型
-- ========================================
CREATE TABLE IF NOT EXISTS data_retention_policies (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    layer VARCHAR(64) NOT NULL UNIQUE COMMENT '数据层标识',
    ttl_days INT NOT NULL COMMENT '保留天数',
    compress_codec VARCHAR(32) DEFAULT 'zstd' COMMENT '压缩编码',
    archive_enabled TINYINT(1) DEFAULT 1 COMMENT '是否归档',
    active_window VARCHAR(32) DEFAULT '02:00-04:00' COMMENT '执行窗口',
    enabled TINYINT(1) DEFAULT 1 COMMENT '是否启用',
    updated_by BIGINT COMMENT '更新人',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '数据保留策略';

CREATE TABLE IF NOT EXISTS lifecycle_job_runs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    job_id VARCHAR(64) NOT NULL UNIQUE COMMENT '作业运行ID',
    job_type VARCHAR(32) NOT NULL COMMENT '作业类型',
    trigger_mode VARCHAR(16) NOT NULL COMMENT '触发模式:auto/manual',
    status VARCHAR(32) NOT NULL COMMENT '运行状态',
    start_at DATETIME NOT NULL COMMENT '开始时间',
    end_at DATETIME COMMENT '结束时间',
    bytes_before BIGINT DEFAULT 0 COMMENT '执行前占用字节',
    bytes_after BIGINT DEFAULT 0 COMMENT '执行后占用字节',
    reclaimed_bytes BIGINT DEFAULT 0 COMMENT '释放字节',
    error_summary VARCHAR(1000) COMMENT '错误摘要',
    created_by BIGINT COMMENT '触发用户',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_job_type_start (job_type, start_at),
    INDEX idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '生命周期作业运行记录';

CREATE TABLE IF NOT EXISTS storage_usage_snapshots (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    ts DATETIME NOT NULL COMMENT '采样时间',
    mysql_bytes BIGINT DEFAULT 0 COMMENT 'MySQL占用字节',
    clickhouse_bytes BIGINT DEFAULT 0 COMMENT 'ClickHouse占用字节',
    kafka_bytes BIGINT DEFAULT 0 COMMENT 'Kafka占用字节',
    lakehouse_bytes BIGINT DEFAULT 0 COMMENT 'Lakehouse占用字节',
    docker_wsl_bytes BIGINT DEFAULT 0 COMMENT 'DockerDesktopWSL占用字节',
    growth_rate DECIMAL(12, 6) DEFAULT 0 COMMENT '增长率',
    metadata JSON COMMENT '扩展元数据',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_ts (ts)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '存储使用快照';

-- 默认租户与角色
INSERT INTO tenants (tenant_code, tenant_name, status)
VALUES ('default', 'Default Tenant', 1)
ON DUPLICATE KEY UPDATE
    tenant_name = VALUES(tenant_name),
    status = VALUES(status),
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO roles (role_code, role_name, description)
VALUES ('ROLE_ADMIN', '管理员', '系统管理员'),
       ('ROLE_OPS', '运维人员', '平台运维与存储治理'),
       ('ROLE_USER', '普通用户', '普通用户')
ON DUPLICATE KEY UPDATE
    role_name = VALUES(role_name),
    description = VALUES(description),
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO data_retention_policies
    (layer, ttl_days, compress_codec, archive_enabled, active_window, enabled, updated_by)
VALUES
    ('MYSQL_ALERT_RECORDS', 30, 'zstd', 0, '02:00-04:00', 1, 0),
    ('MYSQL_API_AUDIT_LOGS', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('MYSQL_BACKTEST_RUNS', 365, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ODS_TRADE_RAW', 30, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWD_TRADE_NORM', 60, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWS_FUSED_TICKER_1S', 30, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWS_KLINE_1M', 90, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_FEATURE_SNAPSHOT_1M', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_MODEL_SIGNAL_1M', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_MODEL_DRIFT_1H', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_DQ_METRICS_1M', 90, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_SOURCE_HEALTH_1M', 90, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_TRADE_DETAILS', 30, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_KLINE_DATA', 90, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_MARKET_STATS', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('LAKEHOUSE_ODS', 730, 'zstd', 1, '02:00-04:00', 1, 0),
    ('LAKEHOUSE_DWD', 730, 'zstd', 1, '02:00-04:00', 1, 0),
    ('LAKEHOUSE_PARQUET', 730, 'zstd', 1, '02:00-04:00', 1, 0),
    -- 新增多时间粒度 K 线表（LT3）
    ('CLICKHOUSE_DWS_KLINE_5M',  180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWS_KLINE_15M', 365, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWS_KLINE_1H',  730, 'zstd', 1, '02:00-04:00', 1, 0),
    -- 跨交易所套利告警表（LT6）
    ('CLICKHOUSE_ADS_ARBITRAGE_ALERTS', 180, 'zstd', 1, '02:00-04:00', 1, 0)
ON DUPLICATE KEY UPDATE
    ttl_days = VALUES(ttl_days),
    compress_codec = VALUES(compress_codec),
    archive_enabled = VALUES(archive_enabled),
    active_window = VALUES(active_window),
    enabled = VALUES(enabled),
    updated_at = CURRENT_TIMESTAMP;

-- ========================================
-- 插入初始数据
-- ========================================
-- INSERT INTO
--     symbol_config (symbol,base_currency,quote_currency,display_name,
--         min_price,max_price,price_precision,is_active,collect_enabled)
-- VALUES ('BTCUSDT','BTC','USDT','比特币/USDT',10000.00,150000.00,2,1,1),
--        ('ETHUSDT','ETH','USDT','以太坊/USDT',1000.00,10000.00,2,1,1),
--        ('BNBUSDT','BNB','USDT','BNB/USDT',100.00,1000.00,2,1,1),
--        ('SOLUSDT','SOL','USDT','Solana/USDT',10.00,500.00,2,1,1)
-- ON DUPLICATE KEY UPDATE
--     base_currency = VALUES(base_currency),
--     display_name = VALUES(display_name),
--     min_price = VALUES(min_price),
--     max_price = VALUES(max_price),
--     is_active = VALUES(is_active),
--     collect_enabled = VALUES(collect_enabled),
--     updated_at = CURRENT_TIMESTAMP;
-- 插入交易对配置（OKX支持的主流币种 - 与docker-compose.yml中的OKX_SYMBOLS一致）
INSERT INTO
    symbol_config (
        symbol,
        base_currency,
        quote_currency,
        display_name,
        min_price,
        max_price,
        price_precision,
        is_active,
        collect_enabled
    )
VALUES ('BTC-USDT','BTC','USDT','比特币/USDT',10000.00,150000.00,2,1,1),
    ('ETH-USDT','ETH','USDT','以太坊/USDT',1000.00,10000.00,2,1,1),
    (
        'BNB-USDT',
        'BNB',
        'USDT',
        'BNB/USDT',
        100.00,
        1000.00,
        2,
        1,
        1
    ),
    (
        'SOL-USDT',
        'SOL',
        'USDT',
        'Solana/USDT',
        10.00,
        500.00,
        2,
        1,
        1
    )
ON DUPLICATE KEY UPDATE
    base_currency = VALUES(base_currency),
    display_name = VALUES(display_name),
    min_price = VALUES(min_price),
    max_price = VALUES(max_price),
    is_active = VALUES(is_active),
    collect_enabled = VALUES(collect_enabled),
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO model_registry_entries
    (role, model_name, model_version, feature_version, training_window, artifact_uri, artifact_sha256,
     training_dataset, metrics_json, status, registered_by, promoted_at)
SELECT
    'baseline',
    'stat-v1',
    'stat-v1.technical-v1',
    'technical-1m-v1',
    'rule-calibrated-bootstrap',
    'registry://models/stat-v1/technical-v1',
    'config-managed-stat-v1-technical-v1',
    'clickhouse://ads_feature_snapshot_1m/bootstrap-rule-calibration',
    JSON_OBJECT(),
    'ACTIVE',
    'system',
    CURRENT_TIMESTAMP(3)
WHERE NOT EXISTS (
    SELECT 1
    FROM model_registry_entries
    WHERE LOWER(role) = 'baseline'
      AND UPPER(status) = 'ACTIVE'
)
ON DUPLICATE KEY UPDATE
    feature_version = VALUES(feature_version),
    training_window = VALUES(training_window),
    artifact_uri = VALUES(artifact_uri),
    artifact_sha256 = VALUES(artifact_sha256),
    training_dataset = VALUES(training_dataset),
    metrics_json = VALUES(metrics_json),
    status = VALUES(status),
    registered_by = VALUES(registered_by),
    promoted_at = VALUES(promoted_at),
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO model_registry_entries
    (role, model_name, model_version, feature_version, training_window, artifact_uri, artifact_sha256,
     training_dataset, metrics_json, status, registered_by, promoted_at)
SELECT
    'canary',
    'dl-v1',
    'dl-v1.onnx-v1',
    'technical-1m-v1',
    'offline-xgboost-bootstrap',
    'registry://models/dl-v1/onnx-v1',
    'config-managed-dl-v1-onnx-v1',
    'clickhouse://ads_feature_snapshot_1m/offline-xgboost-bootstrap',
    JSON_OBJECT(),
    'REGISTERED',
    'system',
    NULL
ON DUPLICATE KEY UPDATE
    feature_version = VALUES(feature_version),
    training_window = VALUES(training_window),
    artifact_uri = VALUES(artifact_uri),
    artifact_sha256 = VALUES(artifact_sha256),
    training_dataset = VALUES(training_dataset),
    metrics_json = VALUES(metrics_json),
    status = VALUES(status),
    registered_by = VALUES(registered_by),
    promoted_at = VALUES(promoted_at),
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO model_registry_audits
    (model_registry_id, model_name, model_version, change_type, status, artifact_uri, artifact_sha256, reason, operator)
SELECT
    e.id,
    e.model_name,
    e.model_version,
    'BOOTSTRAPPED',
    e.status,
    e.artifact_uri,
    e.artifact_sha256,
    'mysql-init-seed',
    'system'
FROM model_registry_entries e
WHERE NOT EXISTS (
    SELECT 1
    FROM model_registry_audits a
    WHERE a.model_name = e.model_name
      AND a.model_version = e.model_version
      AND a.change_type = 'BOOTSTRAPPED'
);

-- 插入默认映射（OKX/Binance/Bybit）
INSERT INTO instrument_dim (exchange, source_symbol, std_symbol, base_currency, quote_currency, status)
VALUES
    ('okx', 'BTC-USDT', 'BTC-USDT', 'BTC', 'USDT', 1),
    ('okx', 'ETH-USDT', 'ETH-USDT', 'ETH', 'USDT', 1),
    ('okx', 'BNB-USDT', 'BNB-USDT', 'BNB', 'USDT', 1),
    ('okx', 'SOL-USDT', 'SOL-USDT', 'SOL', 'USDT', 1),
    ('binance', 'BTCUSDT', 'BTC-USDT', 'BTC', 'USDT', 1),
    ('binance', 'ETHUSDT', 'ETH-USDT', 'ETH', 'USDT', 1),
    ('binance', 'BNBUSDT', 'BNB-USDT', 'BNB', 'USDT', 1),
    ('binance', 'SOLUSDT', 'SOL-USDT', 'SOL', 'USDT', 1),
    ('bybit', 'BTCUSDT', 'BTC-USDT', 'BTC', 'USDT', 1),
    ('bybit', 'ETHUSDT', 'ETH-USDT', 'ETH', 'USDT', 1),
    ('bybit', 'BNBUSDT', 'BNB-USDT', 'BNB', 'USDT', 1),
    ('bybit', 'SOLUSDT', 'SOL-USDT', 'SOL', 'USDT', 1),
    -- 非 USDT 计价货币（用于多计价扩展与用户自定义）
    ('okx', 'BTC-USDC', 'BTC-USDC', 'BTC', 'USDC', 1),
    ('okx', 'ETH-USDC', 'ETH-USDC', 'ETH', 'USDC', 1),
    ('okx', 'BNB-USDC', 'BNB-USDC', 'BNB', 'USDC', 1),
    ('okx', 'SOL-USDC', 'SOL-USDC', 'SOL', 'USDC', 1),
    ('okx', 'ETH-BTC', 'ETH-BTC', 'ETH', 'BTC', 1),
    ('okx', 'BNB-BTC', 'BNB-BTC', 'BNB', 'BTC', 1),
    ('okx', 'SOL-BTC', 'SOL-BTC', 'SOL', 'BTC', 1),
    ('okx', 'BNB-ETH', 'BNB-ETH', 'BNB', 'ETH', 1),
    ('okx', 'SOL-ETH', 'SOL-ETH', 'SOL', 'ETH', 1),
    ('binance', 'BTCUSDC', 'BTC-USDC', 'BTC', 'USDC', 1),
    ('binance', 'ETHUSDC', 'ETH-USDC', 'ETH', 'USDC', 1),
    ('binance', 'BNBUSDC', 'BNB-USDC', 'BNB', 'USDC', 1),
    ('binance', 'SOLUSDC', 'SOL-USDC', 'SOL', 'USDC', 1),
    ('binance', 'ETHBTC', 'ETH-BTC', 'ETH', 'BTC', 1),
    ('binance', 'BNBBTC', 'BNB-BTC', 'BNB', 'BTC', 1),
    ('binance', 'SOLBTC', 'SOL-BTC', 'SOL', 'BTC', 1),
    ('binance', 'BNBETH', 'BNB-ETH', 'BNB', 'ETH', 1),
    ('binance', 'SOLETH', 'SOL-ETH', 'SOL', 'ETH', 1),
    ('bybit', 'BTCUSDC', 'BTC-USDC', 'BTC', 'USDC', 1),
    ('bybit', 'ETHUSDC', 'ETH-USDC', 'ETH', 'USDC', 1),
    ('bybit', 'BNBUSDC', 'BNB-USDC', 'BNB', 'USDC', 1),
    ('bybit', 'SOLUSDC', 'SOL-USDC', 'SOL', 'USDC', 1),
    ('bybit', 'ETHBTC', 'ETH-BTC', 'ETH', 'BTC', 1),
    ('bybit', 'BNBBTC', 'BNB-BTC', 'BNB', 'BTC', 1),
    ('bybit', 'SOLBTC', 'SOL-BTC', 'SOL', 'BTC', 1),
    ('bybit', 'BNBETH', 'BNB-ETH', 'BNB', 'ETH', 1),
    ('bybit', 'SOLETH', 'SOL-ETH', 'SOL', 'ETH', 1)
ON DUPLICATE KEY UPDATE
    std_symbol = VALUES(std_symbol),
    base_currency = VALUES(base_currency),
    quote_currency = VALUES(quote_currency),
    status = VALUES(status),
    updated_at = CURRENT_TIMESTAMP;

-- 插入默认预警策略配置（4个主流币种 - 与前端默认策略一致）
DELETE sc1
FROM strategy_config sc1
INNER JOIN strategy_config sc2
    ON IFNULL(sc1.tenant_id, 1) = IFNULL(sc2.tenant_id, 1)
    AND IFNULL(sc1.user_id, 0) = IFNULL(sc2.user_id, 0)
    AND sc1.strategy_name = sc2.strategy_name
    AND sc1.id > sc2.id;

CALL sp_add_index_if_missing('strategy_config', 'uk_strategy_name_scope', 'UNIQUE KEY `uk_strategy_name_scope` (`tenant_id`, `user_id_norm`, `strategy_name`)');

INSERT INTO
    strategy_config (
        tenant_id,
        user_id,
        visibility,
        is_deleted,
        strategy_name,
        strategy_type,
        symbols,
        parameters,
        description,
        enabled
    )
VALUES (
        1,
        NULL,
        'PRIVATE',
        0,
        'BTC 价格暴涨监控',
        'PRICE_SPIKE',
        'BTC-USDT',
        '{"threshold": 5, "timeWindow": 60}',
        '当BTC价格1小时内涨幅超过5%时触发',
        1
    ),
    (
        1,
        NULL,
        'PRIVATE',
        0,
        'ETH 价格暴跌预警',
        'PRICE_DROP',
        'ETH-USDT',
        '{"threshold": 3, "timeWindow": 30}',
        '当ETH价格30分钟内跌幅超过3%时触发',
        1
    ),
    (
        1,
        NULL,
        'PRIVATE',
        0,
        'BNB 交易量异常检测',
        'VOLUME_ANOMALY',
        'BNB-USDT',
        '{"multiplier": 3, "baseWindow": 24}',
        '当BNB交易量超过24小时均值3倍时触发',
        1
    ),
    (1,NULL,'PRIVATE',0,'SOL 巨鲸交易监控','WHALE_TRADE','SOL-USDT','{"minAmount": 100000}','当SOL单笔交易金额超过10万USDT时触发',1)
ON DUPLICATE KEY UPDATE
    strategy_type = VALUES(strategy_type),
    symbols = VALUES(symbols),
    parameters = VALUES(parameters),
    description = VALUES(description),
    enabled = VALUES(enabled),
    visibility = VALUES(visibility),
    is_deleted = VALUES(is_deleted),
    updated_at = CURRENT_TIMESTAMP;

-- 注意：不再插入示例预警记录，预警应由系统实时检测生成

-- ========================================
-- 创建视图 - 未读预警统计
-- ========================================
CREATE OR REPLACE VIEW v_unread_alerts_summary AS
SELECT
    symbol,
    alert_type,
    severity,
    COUNT(*) as count,
    MAX(trigger_time) as latest_trigger_time
FROM alert_records
WHERE
    is_read = 0
GROUP BY
    symbol,
    alert_type,
    severity
ORDER BY latest_trigger_time DESC;

-- ========================================
-- 创建存储过程 - 清理历史预警
-- ========================================
DELIMITER //
DROP PROCEDURE IF EXISTS sp_cleanup_old_alerts //
CREATE PROCEDURE sp_cleanup_old_alerts(IN days INT)
BEGIN
    DELETE FROM alert_records
    WHERE created_at < DATE_SUB(NOW(), INTERVAL days DAY);

    SELECT CONCAT('Deleted alerts older than ', days, ' days') as result;
END //

DROP PROCEDURE IF EXISTS sp_cleanup_storage_data //
CREATE PROCEDURE sp_cleanup_storage_data(IN p_alert_days INT, IN p_audit_days INT, IN p_backtest_days INT)
BEGIN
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

-- ========================================
-- 8. 叙事与个人决策治理表（第四阶段新增）
-- ========================================
CREATE TABLE IF NOT EXISTS user_report_subscriptions (
    id VARCHAR(64) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    email VARCHAR(128),
    report_type VARCHAR(16) NOT NULL, -- "DAILY", "WEEKLY"
    enabled BOOLEAN DEFAULT TRUE,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_user_type (user_id, report_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户报告订阅关系表';

CREATE TABLE IF NOT EXISTS shared_replays (
    id VARCHAR(64) PRIMARY KEY,
    title VARCHAR(128) NOT NULL,
    description VARCHAR(512),
    original_user_id_hash VARCHAR(64) NOT NULL,
    event_time DATETIME NOT NULL,
    symbol VARCHAR(16) NOT NULL,
    mutation_spec TEXT NOT NULL,
    post_outcome_analysis TEXT,
    likes INT DEFAULT 0,
    downloads INT DEFAULT 0,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    KEY idx_symbol (symbol),
    KEY idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='匿名共享反事实回放画廊表';

CREATE TABLE IF NOT EXISTS decision_journals (
    id VARCHAR(64) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    action_type VARCHAR(32) NOT NULL, -- "CEP_CHANGE", "SIGNAL_VERDICT", "REPLAY_RUN"
    action_detail TEXT NOT NULL,
    feature_snapshot TEXT,            -- 发生该动作时的特征快照
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    KEY idx_user_created (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户决策行为记录表';

DROP PROCEDURE IF EXISTS sp_add_column_if_missing;
DROP PROCEDURE IF EXISTS sp_add_index_if_missing;

SELECT 'MySQL database initialized successfully!' as status;
