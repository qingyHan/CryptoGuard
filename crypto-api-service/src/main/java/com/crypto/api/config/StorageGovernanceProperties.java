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
    /** 中断清理超过有效期后可由新执行者重新执行。 */
    private long lifecycleLeaseMs = 300000;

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
     * 数据卷磁盘探测路径（跨平台磁盘风险主源）。
     * <p>
     * 默认探测容器/JVM 根文件系统 {@code /}——单机部署下即宿主/Docker VM 磁盘，
     * 通过 {@code File.getTotalSpace()/getUsableSpace()} 取真实占用，任何设备/容器均可用，
     * 替代仅 Windows 可生成的 Docker-WSL 审计文件，根治"换设备无数值"。
     * </p>
     */
    private String dataVolumePath = "/";

    /**
     * Kafka 日志目录（可选）。配置后按目录大小统计 Kafka 占用；为空则不统计（不再伪造 0）。
     */
    private String kafkaLogDir = "";

    /**
     * 是否启用 Docker 审计文件 override（默认关闭）。
     * <p>
     * 关闭时一律以 {@link #dataVolumePath} 文件系统探测为权威源——避免仓库内陈旧的
     * {@code docker-storage-latest.json} 覆盖真实卷占用导致误报。仅在 Windows 上有
     * 新鲜审计文件且确需 Docker-WSL 精细遥测时再显式开启。
     * </p>
     */
    private boolean dockerAuditOverrideEnabled = false;

    /**
     * Docker 存储审计文件（JSON）——可选增强。
     * <p>
     * 当 Windows 侧 {@code Collect-DockerDesktopWslUsage.ps1} 生成了该文件且可读时，
     * 作为更精细的 Docker-WSL 遥测 override 叠加；缺失时自动退回 {@link #dataVolumePath} 卷探测。
     * </p>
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
    private long dockerWslWarnBytes = 0L;

    /**
     * DockerDesktopWSL 占用告警阈值（CRITICAL，bytes，0=禁用）
     */
    private long dockerWslCriticalBytes = 0L;
}
