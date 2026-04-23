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

    private final StorageGovernanceService storageGovernanceService;
    private final StorageGovernanceProperties properties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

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
        if ("CRITICAL".equalsIgnoreCase(level)) {
            log.error("Storage risk CRITICAL: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
        } else if ("WARN".equalsIgnoreCase(level)) {
            log.warn("Storage risk WARN: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
        } else if ("UNKNOWN".equalsIgnoreCase(level)) {
            log.warn("Storage risk UNKNOWN: reason={}, dockerWslUsedBytes={}, usageRate={}", reason, usedBytes, usageRate);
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
