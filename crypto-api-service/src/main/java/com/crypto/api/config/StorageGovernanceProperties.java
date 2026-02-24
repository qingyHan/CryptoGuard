package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 存储治理配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.storage")
public class StorageGovernanceProperties {

    /**
     * 存储快照持久化开关
     */
    private boolean snapshotEnabled = true;

    /**
     * 自动任务 cron
     */
    private String autoCron = "0 0 2 * * *";

    /**
     * 自动任务最大重试次数
     */
    private int maxRetries = 2;

    /**
     * Lakehouse ODS 路径
     */
    private String lakehouseOdsPath = "lakehouse/ods";

    /**
     * Lakehouse DWD 路径
     */
    private String lakehouseDwdPath = "lakehouse/dwd";

    /**
     * Lakehouse Parquet 路径
     */
    private String lakehouseParquetPath = "lakehouse/parquet";

    /**
     * Docker 存储审计文件（JSON）
     */
    private String dockerAuditReportPath = "deploy/reports/docker-storage-latest.json";

    /**
     * 使用趋势默认天数
     */
    private int trendDaysDefault = 7;

    /**
     * 快照采样间隔
     */
    private long snapshotIntervalMs = 300000;

    /**
     * 是否启用存储阈值风险告警
     */
    private boolean riskAlertEnabled = true;

    /**
     * DockerDesktopWSL 占用率告警阈值（WARN）
     */
    private double dockerWslWarnRate = 0.70;

    /**
     * DockerDesktopWSL 占用率告警阈值（CRITICAL）
     */
    private double dockerWslCriticalRate = 0.85;

    /**
     * DockerDesktopWSL 占用告警阈值（WARN，bytes，0=禁用）
     */
    private long dockerWslWarnBytes = 85899345920L;

    /**
     * DockerDesktopWSL 占用告警阈值（CRITICAL，bytes，0=禁用）
     */
    private long dockerWslCriticalBytes = 107374182400L;
}
