package com.crypto.api.service;

import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 存储治理调度任务
 */
@Slf4j
@Component
public class StorageGovernanceScheduler {

    private static final String AUTO_LIFECYCLE_JOB_NAME = "storage-governance-auto-lifecycle";
    private static final String SNAPSHOT_JOB_NAME = "storage-governance-snapshot";
    private static final String RECOVERY_JOB_NAME = "storage-governance-recovery";

    private final StorageGovernanceService storageGovernanceService;
    private final StorageGovernanceProperties properties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    /**
     * 上一次存储风险级别，用于「级别翻转才告警」的日志抑制。
     * 与 LatencyMonitorService 同模式：稳定态（如 dev 环境 usageRate 无法测算导致的
     * 持续 WARN/UNKNOWN）不再每周期刷屏，仅在级别变化时打一条。
     */
    private volatile String lastRiskLevel = null;

    public StorageGovernanceScheduler(StorageGovernanceService storageGovernanceService,
            StorageGovernanceProperties properties,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.storageGovernanceService = storageGovernanceService;
        this.properties = properties;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(cron = "${crypto.storage.autoCron:0 0 2 * * *}")
    public void runAutoLifecycle() {
        scheduledJobCoordinator.run(AUTO_LIFECYCLE_JOB_NAME, this::runAutoLifecycleInternal);
    }

    private void runAutoLifecycleInternal() {
        int retries = Math.max(0, properties.getMaxRetries());
        int attempt = 0;
        while (attempt <= retries) {
            attempt++;
            LifecycleJobRun run = storageGovernanceService.triggerLifecycleJob(
                    "RETENTION_CYCLE",
                    "auto",
                    0L,
                    false,
                    false);
            if (run != null && "SUCCESS".equalsIgnoreCase(run.getStatus())) {
                return;
            }
            if (attempt <= retries) {
                log.warn("Auto lifecycle failed, retrying attempt {}/{}", attempt, retries);
                try {
                    Thread.sleep(1000L * attempt);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Scheduled(fixedDelayString = "${crypto.storage.recovery-interval-ms:60000}")
    public void recoverInterruptedLifecycle() {
        scheduledJobCoordinator.run(RECOVERY_JOB_NAME, storageGovernanceService::recoverExpiredLifecycleJob);
    }

    @Scheduled(fixedRateString = "${crypto.storage.snapshotIntervalMs:300000}")
    public void captureSnapshot() {
        scheduledJobCoordinator.run(SNAPSHOT_JOB_NAME, this::captureSnapshotInternal);
    }

    private void captureSnapshotInternal() {
        LocalDateTime bucketTs = floorToInterval(DateTimeUtil.nowUtc(), properties.getSnapshotIntervalMs());
        storageGovernanceService.captureSnapshotIfAbsent("auto", "periodic", bucketTs);
        Map<String, Object> overview = storageGovernanceService.getStorageOverview();
        Object riskObj = overview.get("storageRisk");
        if (!(riskObj instanceof Map<?, ?> risk)) {
            return;
        }

        Object levelValue = risk.get("level");
        String level = levelValue == null ? "HEALTHY" : String.valueOf(levelValue);
        Object usageRate = risk.get("dockerWslUsageRate");
        Object usedBytes = risk.get("dockerWslUsedBytes");
        Object reason = risk.get("reason");

        // 级别翻转检测：相同级别不重复刷日志
        String prev = lastRiskLevel;
        lastRiskLevel = level;
        boolean changed = !level.equalsIgnoreCase(prev == null ? "" : prev);

        if ("CRITICAL".equalsIgnoreCase(level)) {
            // CRITICAL 始终 error（磁盘真要满了，必须每轮可见）
            log.error("Storage risk CRITICAL: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
        } else if ("WARN".equalsIgnoreCase(level)) {
            // WARN 仅在进入时告警一次；持续 WARN 降 DEBUG
            if (changed) {
                log.warn("Storage risk WARN: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
            } else {
                log.debug("Storage risk still WARN: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
            }
        } else if ("UNKNOWN".equalsIgnoreCase(level)) {
            // UNKNOWN 多为环境性（审计不可读），降 DEBUG；首次进入 INFO 提示一次
            if (changed) {
                log.info("Storage risk UNKNOWN (audit unavailable): reason={}, dockerWslUsedBytes={}", reason, usedBytes);
            } else {
                log.debug("Storage risk still UNKNOWN: reason={}", reason);
            }
        } else if (changed && ("WARN".equalsIgnoreCase(prev) || "CRITICAL".equalsIgnoreCase(prev) || "UNKNOWN".equalsIgnoreCase(prev))) {
            // 从异常恢复到 HEALTHY，打一条 INFO 便于追溯
            log.info("Storage risk recovered to {}: dockerWslUsedBytes={}, usageRate={}", level, usedBytes, usageRate);
        }
    }

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long safeIntervalMs = Math.max(1_000L, intervalMs);
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / safeIntervalMs) * safeIntervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE)
                .withNano(0);
    }
}
