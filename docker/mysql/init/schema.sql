-- 当前 MySQL 模式。由模式所有者在空数据库初始化。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE TABLE alert_ingestion_receipts (
  `event_key` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `alert_record_id` bigint DEFAULT NULL,
  `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`event_key`),
  KEY `idx_alert_receipt_record` (`alert_record_id`),
  KEY `idx_alert_receipt_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE alert_notification_deliveries (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `username` varchar(64) DEFAULT NULL COMMENT '用户名',
  `alert_record_id` bigint DEFAULT NULL COMMENT '预警记录ID',
  `alert_id` varchar(64) DEFAULT NULL COMMENT '预警唯一标识',
  `symbol` varchar(32) DEFAULT NULL COMMENT '交易对',
  `severity` varchar(16) DEFAULT NULL COMMENT '严重程度',
  `channel` varchar(32) NOT NULL COMMENT '通知渠道',
  `delivery_status` varchar(16) NOT NULL COMMENT '送达状态',
  `routing_reason` varchar(64) DEFAULT NULL COMMENT '路由原因',
  `notification_type` varchar(32) DEFAULT 'ALERT' COMMENT '通知类型',
  `payload_json` json DEFAULT NULL COMMENT '可重试的外送载荷',
  `idempotency_key` varchar(128) DEFAULT NULL COMMENT '通知幂等键',
  `window_start` datetime(3) DEFAULT NULL COMMENT '聚合窗口开始时间',
  `window_end` datetime(3) DEFAULT NULL COMMENT '聚合窗口结束时间',
  `delivered_at` datetime(3) DEFAULT NULL COMMENT '送达时间',
  `read_at` datetime(3) DEFAULT NULL COMMENT '阅读时间',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `attempt_count` int NOT NULL DEFAULT '0',
  `next_attempt_at` datetime(3) DEFAULT NULL,
  `claim_token` char(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_notification_idempotency` (`tenant_id`,`user_id`,`channel`,`idempotency_key`),
  KEY `idx_alert_notification_user` (`tenant_id`,`user_id`,`created_at`),
  KEY `idx_alert_notification_alert` (`alert_record_id`),
  KEY `idx_alert_notification_status` (`delivery_status`,`created_at`),
  KEY `idx_notification_dispatch` (`notification_type`,`delivery_status`,`next_attempt_at`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='预警通知送达记录';

CREATE TABLE alert_notification_rules (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID；为空表示租户级规则',
  `name` varchar(128) NOT NULL COMMENT '规则名称',
  `symbol_pattern` varchar(64) DEFAULT '*' COMMENT '交易对匹配，支持*通配',
  `severity_min` varchar(16) DEFAULT 'HIGH' COMMENT '最低触发严重度',
  `channel` varchar(32) NOT NULL COMMENT '通知渠道',
  `enabled` tinyint(1) DEFAULT '1' COMMENT '是否启用',
  `quiet_hours_muted` tinyint(1) DEFAULT '1' COMMENT '是否遵循静默时段',
  `max_per_hour` int DEFAULT '60' COMMENT '每小时最大路由次数',
  `routing_reason` varchar(64) DEFAULT 'RULE_MATCHED' COMMENT '路由原因',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_rule_scope_name` (`tenant_id`,`user_id`,`name`),
  KEY `idx_alert_rule_scope` (`tenant_id`,`user_id`,`enabled`),
  KEY `idx_alert_rule_channel` (`channel`,`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='预警通知路由规则';

CREATE TABLE alert_records (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `alert_id` varchar(64) NOT NULL COMMENT '预警唯一标识',
  `alert_type` varchar(32) NOT NULL COMMENT '预警类型',
  `symbol` varchar(20) NOT NULL COMMENT '交易对',
  `severity` enum('LOW','MEDIUM','HIGH','CRITICAL') NOT NULL COMMENT '严重程度',
  `trigger_time` datetime(3) NOT NULL COMMENT '触发时间',
  `current_price` decimal(18,8) DEFAULT NULL COMMENT '当前价格；未知时为空',
  `change_percent` decimal(8,4) DEFAULT NULL COMMENT '涨跌幅百分比',
  `message` text NOT NULL COMMENT '预警消息',
  `metadata` json DEFAULT NULL COMMENT '元数据',
  `strategy_id` bigint DEFAULT NULL COMMENT '关联的策略ID',
  `lifecycle_status` varchar(16) DEFAULT 'OPEN' COMMENT '生命周期状态',
  `fingerprint` char(64) DEFAULT NULL COMMENT '预警去重指纹',
  `dedup_count` int DEFAULT '1' COMMENT '同一指纹聚合次数',
  `first_seen_at` datetime(3) DEFAULT NULL COMMENT '首次出现时间',
  `last_seen_at` datetime(3) DEFAULT NULL COMMENT '最近出现时间',
  `resolved_at` datetime(3) DEFAULT NULL COMMENT '解除时间',
  `suppressed_until` datetime(3) DEFAULT NULL COMMENT '降噪窗口截止时间',
  `routing_channel` varchar(32) DEFAULT 'realtime' COMMENT '路由通道',
  `is_read` tinyint(1) DEFAULT '0' COMMENT '是否已读',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `tenant_id` bigint DEFAULT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `source_exchange` varchar(20) DEFAULT 'unknown' COMMENT '来源交易所',
  `dq_score` decimal(5,4) DEFAULT '1.0000' COMMENT '数据质量分',
  `active_dedup_key` varchar(256) GENERATED ALWAYS AS ((case when ((`lifecycle_status` in (_utf8mb4'OPEN',_utf8mb4'ACKED')) and (`fingerprint` is not null)) then concat(coalesce(`tenant_id`,0),_utf8mb4'|',coalesce(`user_id`,0),_utf8mb4'|',`fingerprint`) end)) STORED COMMENT '活跃预警去重唯一键',
  PRIMARY KEY (`id`),
  UNIQUE KEY `alert_id` (`alert_id`),
  UNIQUE KEY `uk_alert_active_dedup` (`active_dedup_key`),
  KEY `idx_symbol_time` (`symbol`,`trigger_time`),
  KEY `idx_alert_type` (`alert_type`),
  KEY `idx_trigger_time` (`trigger_time`),
  KEY `idx_is_read` (`is_read`),
  KEY `idx_severity` (`severity`),
  KEY `idx_strategy_id` (`strategy_id`),
  KEY `idx_alert_lifecycle` (`lifecycle_status`,`last_seen_at`),
  KEY `idx_alert_fingerprint` (`fingerprint`,`lifecycle_status`),
  KEY `idx_tenant_user` (`tenant_id`,`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='预警记录表';

CREATE TABLE api_audit_logs (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_id` bigint DEFAULT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `endpoint` varchar(255) NOT NULL COMMENT '接口路径',
  `method` varchar(16) NOT NULL COMMENT 'HTTP方法',
  `request_id` varchar(64) DEFAULT NULL COMMENT '请求ID',
  `client_ip` varchar(64) DEFAULT NULL COMMENT '客户端IP',
  `status_code` int DEFAULT NULL COMMENT '响应状态码',
  `duration_ms` bigint DEFAULT NULL COMMENT '耗时毫秒',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_tenant_user` (`tenant_id`,`user_id`),
  KEY `idx_endpoint` (`endpoint`),
  KEY `idx_created_at` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='API审计日志';

CREATE TABLE backtest_jobs (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `job_id` char(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '任务ID（32 位十六进制）',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '提交用户ID',
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'QUEUED / RUNNING / SUCCEEDED / FAILED / CANCELLED',
  `phase` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'QUEUED / LOADING_DATA / RUNNING_STRATEGY / PERSISTING / DONE',
  `cancel_requested` tinyint(1) NOT NULL DEFAULT '0' COMMENT '已请求取消（运行中的任务在下一个检查点停止）',
  `params_json` text COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '提交的回测参数(JSON)',
  `run_id` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '成功时的回测运行ID（backtest_runs.run_id）',
  `data_source` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '成功时实际读取的数据源',
  `engine_mode` varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '成功时的引擎模式',
  `data_version` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '成功时的数据版本',
  `error_code` int DEFAULT NULL COMMENT '失败时的业务码',
  `error_message` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '失败原因（只含面向用户的业务原因）',
  `instance_id` varchar(80) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '执行该任务的 API 实例',
  `created_at` datetime(3) NOT NULL COMMENT '提交时间(UTC)',
  `started_at` datetime(3) DEFAULT NULL COMMENT '开始执行时间(UTC)',
  `finished_at` datetime(3) DEFAULT NULL COMMENT '结束时间(UTC)',
  `heartbeat_at` datetime(3) NOT NULL COMMENT '执行实例最近一次心跳(UTC)',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_backtest_job_id` (`job_id`),
  KEY `idx_backtest_job_owner_status` (`tenant_id`,`user_id`,`status`),
  KEY `idx_backtest_job_status_heartbeat` (`status`,`heartbeat_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='回测任务';

CREATE TABLE backtest_run_tags (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `run_id` varchar(64) NOT NULL COMMENT '回测运行ID',
  `tag_key` varchar(64) NOT NULL COMMENT '标签键',
  `tag_value` varchar(255) NOT NULL COMMENT '标签值',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_run_id` (`run_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='回测运行标签';

CREATE TABLE backtest_runs (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `run_id` varchar(64) NOT NULL COMMENT '回测运行ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `strategy_type` varchar(64) NOT NULL COMMENT '策略类型',
  `symbol` varchar(32) NOT NULL COMMENT '交易对',
  `interval_val` varchar(16) NOT NULL COMMENT '周期',
  `start_time` datetime NOT NULL COMMENT '开始时间',
  `end_time` datetime NOT NULL COMMENT '结束时间',
  `initial_cash` decimal(20,8) NOT NULL COMMENT '初始资金',
  `final_cash` decimal(20,8) DEFAULT NULL COMMENT '最终资金',
  `total_return` decimal(12,6) DEFAULT NULL COMMENT '收益率%',
  `max_drawdown` decimal(12,6) DEFAULT NULL COMMENT '最大回撤%',
  `sharpe_ratio` decimal(12,6) DEFAULT NULL COMMENT '夏普',
  `params_json` text COMMENT '回测参数快照(JSON)',
  `data_snapshot` text COMMENT '数据快照元信息(JSON)',
  `result_json` mediumtext COMMENT '完整回测结果(JSON)',
  `code_version` varchar(64) DEFAULT NULL COMMENT '代码版本',
  `status` varchar(32) DEFAULT 'SUCCESS' COMMENT '状态',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `run_id` (`run_id`),
  KEY `idx_tenant_user` (`tenant_id`,`user_id`),
  KEY `idx_created_at` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='回测运行记录';

CREATE TABLE data_retention_policies (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `layer` varchar(64) NOT NULL COMMENT '数据层标识',
  `ttl_days` int NOT NULL COMMENT '保留天数',
  `compress_codec` varchar(32) DEFAULT 'zstd' COMMENT '压缩编码',
  `archive_enabled` tinyint(1) DEFAULT '1' COMMENT '是否归档',
  `active_window` varchar(32) DEFAULT '02:00-04:00' COMMENT '执行窗口',
  `enabled` tinyint(1) DEFAULT '1' COMMENT '是否启用',
  `updated_by` bigint DEFAULT NULL COMMENT '更新人',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `layer` (`layer`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数据保留策略';

CREATE TABLE decision_journals (
  `id` varchar(64) NOT NULL,
  `tenant_id` bigint DEFAULT NULL,
  `user_id` bigint NOT NULL,
  `action_type` varchar(32) NOT NULL,
  `action_detail` text NOT NULL,
  `feature_snapshot` text,
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_created` (`user_id`,`created_at`),
  KEY `idx_decision_journal_scope_time` (`tenant_id`,`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户决策行为记录表';

CREATE TABLE instrument_dim (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `exchange` varchar(20) NOT NULL COMMENT '交易所',
  `source_symbol` varchar(32) NOT NULL COMMENT '交易所原始symbol',
  `std_symbol` varchar(32) NOT NULL COMMENT '标准化symbol',
  `base_currency` varchar(16) DEFAULT NULL COMMENT '基础币种',
  `quote_currency` varchar(16) DEFAULT NULL COMMENT '计价币种',
  `status` tinyint(1) DEFAULT '1' COMMENT '状态',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_exchange_symbol` (`exchange`,`source_symbol`),
  KEY `idx_std_symbol` (`std_symbol`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='交易所符号映射中心';

CREATE TABLE lifecycle_job_runs (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `job_id` varchar(64) NOT NULL COMMENT '作业运行ID',
  `job_type` varchar(32) NOT NULL COMMENT '作业类型',
  `trigger_mode` varchar(16) NOT NULL COMMENT '触发模式:auto/manual',
  `status` varchar(32) NOT NULL COMMENT '运行状态',
  `start_at` datetime NOT NULL COMMENT '开始时间',
  `end_at` datetime DEFAULT NULL COMMENT '结束时间',
  `bytes_before` bigint DEFAULT '0' COMMENT '执行前占用字节',
  `bytes_after` bigint DEFAULT '0' COMMENT '执行后占用字节',
  `reclaimed_bytes` bigint DEFAULT '0' COMMENT '释放字节',
  `error_summary` varchar(1000) DEFAULT NULL COMMENT '错误摘要',
  `created_by` bigint DEFAULT NULL COMMENT '触发用户',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `claim_token` char(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `lease_until` datetime(3) DEFAULT NULL,
  `attempt_count` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `job_id` (`job_id`),
  KEY `idx_job_type_start` (`job_type`,`start_at`),
  KEY `idx_status` (`status`),
  KEY `idx_lifecycle_recovery` (`status`,`lease_until`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生命周期作业运行记录';

CREATE TABLE model_registry_audits (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `model_registry_id` bigint DEFAULT NULL COMMENT '模型注册ID',
  `model_name` varchar(128) NOT NULL COMMENT '模型名称',
  `model_version` varchar(128) NOT NULL COMMENT '模型版本',
  `change_type` varchar(64) NOT NULL COMMENT '变更类型',
  `status` varchar(32) NOT NULL COMMENT '状态',
  `artifact_uri` varchar(512) DEFAULT NULL COMMENT '模型产物URI',
  `artifact_sha256` varchar(128) DEFAULT NULL COMMENT '模型产物指纹',
  `reason` varchar(512) DEFAULT NULL COMMENT '变更原因',
  `operator` varchar(64) DEFAULT 'system' COMMENT '操作人',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_model_registry_audit_model` (`model_name`,`model_version`,`created_at`),
  KEY `idx_model_registry_audit_change` (`change_type`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='模型注册审计';

CREATE TABLE model_registry_entries (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `role` varchar(32) NOT NULL COMMENT '角色: baseline/canary/challenger',
  `model_name` varchar(128) NOT NULL COMMENT '模型名称',
  `model_version` varchar(128) NOT NULL COMMENT '模型版本',
  `feature_version` varchar(128) NOT NULL COMMENT '特征版本',
  `training_window` varchar(255) NOT NULL COMMENT '训练窗口',
  `artifact_uri` varchar(512) NOT NULL COMMENT '模型产物URI',
  `artifact_sha256` varchar(128) NOT NULL COMMENT '模型产物指纹',
  `training_dataset` varchar(512) NOT NULL COMMENT '训练数据集',
  `metrics_json` json DEFAULT NULL COMMENT '训练/验证指标JSON',
  `status` varchar(32) NOT NULL DEFAULT 'REGISTERED' COMMENT '状态',
  `registered_by` varchar(64) DEFAULT 'system' COMMENT '登记人',
  `promoted_at` datetime(3) DEFAULT NULL COMMENT '晋升时间',
  `active_role` varchar(32) GENERATED ALWAYS AS ((case when (upper(`status`) = _utf8mb4'ACTIVE') then lower(`role`) else NULL end)) STORED COMMENT 'ACTIVE角色唯一键',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_model_registry_role_version` (`role`,`model_name`,`model_version`),
  UNIQUE KEY `uk_model_registry_active_role` (`active_role`),
  KEY `idx_model_registry_status` (`status`,`updated_at`),
  KEY `idx_model_registry_model` (`model_name`,`model_version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物理模型注册表';

CREATE TABLE model_shadow_comparisons (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `comparison_id` varchar(64) NOT NULL COMMENT '影子比较ID',
  `training_run_id` varchar(64) NOT NULL COMMENT '已验证训练运行ID',
  `baseline_model_name` varchar(128) NOT NULL COMMENT '基线模型名称',
  `baseline_model_version` varchar(128) NOT NULL COMMENT '基线模型版本',
  `candidate_model_name` varchar(128) NOT NULL COMMENT '候选模型名称',
  `candidate_model_version` varchar(128) NOT NULL COMMENT '候选模型版本',
  `feature_snapshot_ref` varchar(255) NOT NULL COMMENT '只读特征快照引用',
  `coverage_count` int NOT NULL COMMENT '可比较快照数量',
  `difference_rate` double NOT NULL COMMENT '预测差异率',
  `failure_rate` double NOT NULL COMMENT '影子推断失败率',
  `details_json` json DEFAULT NULL COMMENT '只读比较明细',
  `operator` varchar(64) NOT NULL COMMENT '记录人',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_model_shadow_comparison_id` (`comparison_id`),
  KEY `idx_model_shadow_training_run` (`training_run_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='模型只读影子比较';

CREATE TABLE model_training_runs (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `run_id` varchar(64) NOT NULL COMMENT '不可变训练运行ID',
  `operator` varchar(64) NOT NULL COMMENT '人工发起人',
  `status` varchar(32) NOT NULL COMMENT '运行状态: RUNNING/FAILED/REGISTERED_CANDIDATE',
  `lease_token` varchar(64) DEFAULT NULL COMMENT '当前训练 attempt fencing token',
  `heartbeat_at` datetime(3) DEFAULT NULL COMMENT 'MySQL DB-time heartbeat',
  `lease_expires_at` datetime(3) DEFAULT NULL COMMENT 'MySQL DB-time lease expiry',
  `lifecycle_deadline_at` datetime(3) NOT NULL COMMENT 'MySQL DB-time full lifecycle deadline',
  `running_slot` tinyint GENERATED ALWAYS AS ((case when (upper(`status`) = _utf8mb4'RUNNING') then 1 else NULL end)) STORED COMMENT '全局单 RUNNING 槽位',
  `request_json` json NOT NULL COMMENT '受限请求快照',
  `dataset_snapshot_json` json DEFAULT NULL COMMENT '经验证的数据集快照',
  `training_dataset` varchar(512) DEFAULT NULL COMMENT '真实标签数据集标识',
  `training_window` varchar(255) DEFAULT NULL COMMENT '可复现训练窗口',
  `feature_version` varchar(128) DEFAULT NULL COMMENT '特征版本',
  `sample_count` int DEFAULT NULL COMMENT '样本数',
  `model_name` varchar(128) NOT NULL COMMENT '模型名称',
  `model_version` varchar(128) NOT NULL COMMENT '模型版本',
  `artifact_uri` varchar(512) DEFAULT NULL COMMENT '受控产物路径',
  `artifact_sha256` varchar(128) DEFAULT NULL COMMENT '产物哈希',
  `scorecard_json` json DEFAULT NULL COMMENT '校验后的评分卡',
  `failure_code` varchar(64) DEFAULT NULL COMMENT '失败分类',
  `failure_reason` varchar(512) DEFAULT NULL COMMENT '失败原因',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `completed_at` datetime(3) DEFAULT NULL COMMENT '完成时间',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_model_training_run_id` (`run_id`),
  UNIQUE KEY `uk_model_training_running_slot` (`running_slot`),
  KEY `idx_model_training_status` (`status`,`created_at`),
  KEY `idx_model_training_lease` (`status`,`lease_expires_at`),
  KEY `idx_model_training_model` (`model_name`,`model_version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='受控模型训练运行';

CREATE TABLE paper_trading_position (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `account_id` varchar(64) NOT NULL COMMENT '模拟盘账户ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `symbol` varchar(32) NOT NULL COMMENT '交易对',
  `strategy_type` varchar(64) NOT NULL COMMENT '策略类型',
  `status` varchar(32) DEFAULT 'RUNNING' COMMENT '状态',
  `initial_cash` decimal(20,8) NOT NULL COMMENT '初始资金',
  `trade_count` int DEFAULT '0' COMMENT '已持久化成交数',
  `feed_mode` varchar(32) DEFAULT NULL COMMENT '喂数模式: REALTIME/MANUAL_DEBUG',
  `interval` varchar(16) DEFAULT NULL COMMENT '实时Bar周期',
  `last_bar_timestamp` bigint DEFAULT NULL COMMENT '最后处理Bar时间戳(ms)',
  `last_signal` varchar(16) DEFAULT NULL COMMENT '最后实际应用信号: BUY/SELL/HOLD',
  `signal_source` varchar(32) DEFAULT NULL COMMENT '信号来源: MANUAL/STRATEGY/MODEL/SYSTEM',
  `data_source` varchar(32) DEFAULT NULL COMMENT '行情来源: REALTIME_KLINE/FUSED_TICKER/MANUAL',
  `data_freshness_ms` bigint DEFAULT NULL COMMENT '喂数时数据新鲜度(ms)',
  `source_backtest_run_id` varchar(64) DEFAULT NULL COMMENT '创建来源回测运行ID',
  `source_data_version` varchar(128) DEFAULT NULL COMMENT '来源回测数据版本',
  `source_code_version` varchar(128) DEFAULT NULL COMMENT '来源回测构建版本',
  `source_owner_key` varchar(80) DEFAULT NULL COMMENT '来源账户规范化归属键',
  `params_json` text COMMENT '模拟盘参数快照(JSON)',
  `engine_state_json` mediumtext COMMENT 'BacktestTradingEngine恢复状态(JSON)',
  `result_json` mediumtext COMMENT '当前绩效结果(JSON)',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `feed_progress_json` text,
  `last_feed_attempt_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `account_id` (`account_id`),
  UNIQUE KEY `uk_paper_source_owner_run` (`tenant_id`,`source_owner_key`,`source_backtest_run_id`),
  KEY `idx_paper_tenant_user` (`tenant_id`,`user_id`),
  KEY `idx_paper_symbol_status` (`symbol`,`status`),
  KEY `idx_paper_feed_attempt` (`feed_mode`,`status`,`last_feed_attempt_at`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='模拟盘账户与持仓状态';

CREATE TABLE paper_trading_trade (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `account_id` varchar(64) NOT NULL COMMENT '模拟盘账户ID',
  `trade_index` int NOT NULL COMMENT '账户内成交序号',
  `timestamp_ms` bigint NOT NULL COMMENT '成交时间戳(ms)',
  `type` varchar(16) NOT NULL COMMENT 'BUY/SELL',
  `price` decimal(28,12) NOT NULL COMMENT '成交价',
  `quantity` decimal(28,12) NOT NULL COMMENT '成交数量',
  `profit` decimal(28,12) DEFAULT NULL COMMENT '卖出盈亏',
  `signal` varchar(128) DEFAULT NULL COMMENT '触发信号',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `calculation_mode` varchar(24) DEFAULT NULL,
  `calculated_at_ms` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_paper_trade_index` (`account_id`,`trade_index`),
  KEY `idx_paper_trade_account` (`account_id`,`timestamp_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='模拟盘成交明细';

CREATE TABLE refresh_tokens (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `token` varchar(128) NOT NULL COMMENT 'Refresh Token SHA-256 hash',
  `expires_at` datetime NOT NULL COMMENT '过期时间',
  `revoked` tinyint(1) DEFAULT '0' COMMENT '是否吊销',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_token` (`token`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_expires_at` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='刷新令牌';

CREATE TABLE risk_execution_configs (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID；为空表示租户级默认',
  `symbol` varchar(32) DEFAULT '*' COMMENT '交易对；*表示默认',
  `risk_pct` decimal(8,4) DEFAULT '1.0000' COMMENT '单笔风险比例%',
  `account_equity` decimal(20,8) DEFAULT '10000.00000000' COMMENT '默认账户权益',
  `exposure_warn_pct` decimal(8,4) DEFAULT '50.0000' COMMENT '组合风险告警比例%',
  `exposure_limit_pct` decimal(8,4) DEFAULT '65.0000' COMMENT '组合风险阻断比例%',
  `account_provider` varchar(64) DEFAULT 'CONFIG_FALLBACK' COMMENT '账户适配器名称',
  `config_version` varchar(64) DEFAULT 'risk-default-v1' COMMENT '配置版本',
  `enabled` tinyint(1) DEFAULT '1' COMMENT '是否启用',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_risk_execution_scope` (`tenant_id`,`user_id`,`symbol`),
  KEY `idx_risk_execution_enabled` (`tenant_id`,`user_id`,`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='实时风控执行配置';

CREATE TABLE roles (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `role_code` varchar(64) NOT NULL COMMENT '角色编码',
  `role_name` varchar(128) NOT NULL COMMENT '角色名称',
  `description` varchar(255) DEFAULT NULL COMMENT '描述',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `role_code` (`role_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色表';

CREATE TABLE shared_replays (
  `id` varchar(64) NOT NULL,
  `title` varchar(128) NOT NULL,
  `description` varchar(512) DEFAULT NULL,
  `anonymous_contributor_id` varchar(64) NOT NULL,
  `event_time` datetime NOT NULL,
  `symbol` varchar(16) NOT NULL,
  `mutation_spec` text NOT NULL,
  `post_outcome_analysis` text,
  `likes` int DEFAULT '0',
  `downloads` int DEFAULT '0',
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_symbol` (`symbol`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='匿名共享反事实回放画廊表';

CREATE TABLE storage_usage_snapshots (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `ts` datetime NOT NULL COMMENT '采样时间',
  `mysql_bytes` bigint DEFAULT '0' COMMENT 'MySQL占用字节',
  `clickhouse_bytes` bigint DEFAULT '0' COMMENT 'ClickHouse占用字节',
  `kafka_bytes` bigint DEFAULT '0' COMMENT 'Kafka占用字节',
  `lakehouse_bytes` bigint DEFAULT '0' COMMENT 'Lakehouse占用字节',
  `docker_wsl_bytes` bigint DEFAULT '0' COMMENT 'DockerDesktopWSL占用字节',
  `growth_rate` decimal(12,6) DEFAULT '0.000000' COMMENT '增长率',
  `metadata` json DEFAULT NULL COMMENT '扩展元数据',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ts` (`ts`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='存储使用快照';

CREATE TABLE strategy_config (
  `id` int NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `strategy_name` varchar(100) NOT NULL COMMENT '策略名称',
  `strategy_type` varchar(32) NOT NULL COMMENT '策略类型',
  `symbols` varchar(200) NOT NULL COMMENT '交易对(逗号分隔多个,*表示全部)',
  `enabled` tinyint(1) DEFAULT '1' COMMENT '是否启用',
  `parameters` json NOT NULL COMMENT '策略参数',
  `trigger_count` bigint DEFAULT '0' COMMENT '触发次数',
  `last_trigger_time` datetime DEFAULT NULL COMMENT '最后触发时间',
  `description` varchar(500) DEFAULT NULL COMMENT '描述',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `tenant_id` bigint DEFAULT '1' COMMENT '租户ID',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `user_id_norm` bigint GENERATED ALWAYS AS (ifnull(`user_id`,0)) STORED COMMENT '用户ID归一化(空值=0)',
  `visibility` varchar(16) DEFAULT 'PRIVATE' COMMENT '可见性',
  `version` int DEFAULT '1' COMMENT '版本号',
  `is_deleted` tinyint(1) DEFAULT '0' COMMENT '逻辑删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_strategy_name_scope` (`tenant_id`,`user_id_norm`,`strategy_name`),
  KEY `idx_symbols` (`symbols`),
  KEY `idx_enabled` (`enabled`),
  KEY `idx_strategy_type` (`strategy_type`),
  KEY `idx_tenant_user` (`tenant_id`,`user_id`),
  KEY `idx_visibility` (`visibility`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='策略配置表';

CREATE TABLE symbol_config (
  `id` int NOT NULL AUTO_INCREMENT,
  `symbol` varchar(20) NOT NULL COMMENT '交易对',
  `base_currency` varchar(10) NOT NULL COMMENT '基础货币',
  `quote_currency` varchar(10) NOT NULL COMMENT '报价货币',
  `display_name` varchar(50) DEFAULT NULL COMMENT '显示名称',
  `is_active` tinyint(1) DEFAULT '1' COMMENT '是否激活',
  `collect_enabled` tinyint(1) DEFAULT '1' COMMENT '是否采集数据',
  `min_price` decimal(18,8) DEFAULT NULL COMMENT '最小价格',
  `max_price` decimal(18,8) DEFAULT NULL COMMENT '最大价格',
  `price_precision` int DEFAULT '2' COMMENT '价格精度',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `exchange` varchar(20) DEFAULT 'okx' COMMENT '交易所',
  `source_symbol` varchar(32) DEFAULT NULL COMMENT '交易所原始symbol',
  `std_symbol` varchar(32) DEFAULT NULL COMMENT '标准化symbol',
  `status` tinyint(1) DEFAULT '1' COMMENT '状态',
  PRIMARY KEY (`id`),
  UNIQUE KEY `symbol` (`symbol`),
  KEY `idx_active` (`is_active`),
  KEY `idx_collect_enabled` (`collect_enabled`),
  KEY `idx_exchange_symbol` (`exchange`,`source_symbol`),
  KEY `idx_std_symbol` (`std_symbol`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='交易对配置表';

CREATE TABLE tenants (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_code` varchar(64) NOT NULL COMMENT '租户编码',
  `tenant_name` varchar(128) NOT NULL COMMENT '租户名称',
  `status` tinyint(1) DEFAULT '1' COMMENT '状态',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `tenant_code` (`tenant_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='租户表';

CREATE TABLE user_report_subscriptions (
  `id` varchar(64) NOT NULL,
  `user_id` bigint NOT NULL,
  `email` varchar(128) DEFAULT NULL,
  `report_type` varchar(16) NOT NULL,
  `enabled` tinyint(1) DEFAULT '1',
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_user_type` (`user_id`,`report_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户报告订阅关系表';

CREATE TABLE user_roles (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `role_id` bigint NOT NULL COMMENT '角色ID',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_role` (`user_id`,`role_id`),
  KEY `idx_role_id` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户角色关联';

CREATE TABLE user_symbol_preferences (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `symbol` varchar(32) NOT NULL COMMENT '交易对',
  `sort_order` int DEFAULT '0' COMMENT '排序',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_user_symbol` (`tenant_id`,`user_id`,`symbol`),
  KEY `idx_tenant_user_sort` (`tenant_id`,`user_id`,`sort_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户交易对偏好';

CREATE TABLE users (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `tenant_id` bigint NOT NULL COMMENT '租户ID',
  `username` varchar(64) NOT NULL COMMENT '用户名',
  `password_hash` varchar(255) NOT NULL COMMENT '密码哈希',
  `display_name` varchar(128) DEFAULT NULL COMMENT '显示名',
  `email` varchar(128) DEFAULT NULL COMMENT '邮箱',
  `status` tinyint(1) DEFAULT '1' COMMENT '状态',
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `username` (`username`),
  KEY `idx_tenant_id` (`tenant_id`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户表';

CREATE TABLE shared_replay_likes (
  `replay_id` varchar(64) NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`replay_id`,`user_id`),
  KEY `idx_shared_replay_likes_user` (`user_id`,`created_at`),
  CONSTRAINT `fk_shared_replay_likes_replay` FOREIGN KEY (`replay_id`) REFERENCES `shared_replays` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='每个认证用户对共享回放的唯一点赞记录';

-- 启动所需的业务种子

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

    ('CLICKHOUSE_DWS_KLINE_5M',  180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWS_KLINE_15M', 365, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_DWS_KLINE_1H',  730, 'zstd', 1, '02:00-04:00', 1, 0),

    ('CLICKHOUSE_ADS_ARBITRAGE_ALERTS', 180, 'zstd', 1, '02:00-04:00', 1, 0)
ON DUPLICATE KEY UPDATE
    ttl_days = VALUES(ttl_days),
    compress_codec = VALUES(compress_codec),
    archive_enabled = VALUES(archive_enabled),
    active_window = VALUES(active_window),
    enabled = VALUES(enabled),
    updated_at = CURRENT_TIMESTAMP;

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
    'rule-baseline',
    'rule-baseline-2026-08',
    'technical-1m',
    'deterministic-rule-spec-2026-08',
    'rules://deterministic-signal-score',
    'c6bebea94fb82254ccfc6519877f04d42f3c093f5a638472c23445da24aff4b1',
    'rules://deterministic-signal-score',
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
    'linear-candidate',
    'linear-candidate-2026-08',
    'technical-1m',
    'candidate-training-not-scheduled',
    'worker://training/linear-candidate',
    '0000000000000000000000000000000000000000000000000000000000000000',
    'worker://training/linear-candidate',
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

INSERT INTO data_retention_policies
    (layer, ttl_days, compress_codec, archive_enabled, active_window, enabled, updated_by)
VALUES
    ('CLICKHOUSE_ADS_MODEL_SIGNAL_ACTIVE_1M', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M', 180, 'zstd', 1, '02:00-04:00', 1, 0),
    ('CLICKHOUSE_ADS_DQ_EVENT_QUARANTINE', 90, 'zstd', 1, '02:00-04:00', 1, 0);

CREATE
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

SET @cryptoguard_original_sql_mode = @@SESSION.sql_mode;
SET SESSION sql_mode = CONCAT_WS(',', NULLIF(@@SESSION.sql_mode, ''), 'IGNORE_SPACE');
DELIMITER //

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
SET SESSION sql_mode = @cryptoguard_original_sql_mode;
