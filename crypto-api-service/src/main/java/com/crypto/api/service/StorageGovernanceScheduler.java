package com.crypto.api.service;

import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.LifecycleJobRun;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 存储治理调度任务
 */
@Slf4j
@Component
public class StorageGovernanceScheduler {

    private final StorageGovernanceService storageGovernanceService;
    private final StorageGovernanceProperties properties;

    public StorageGovernanceScheduler(StorageGovernanceService storageGovernanceService,
            StorageGovernanceProperties properties) {
        this.storageGovernanceService = storageGovernanceService;
        this.properties = properties;
    }

    @Scheduled(cron = "${crypto.storage.autoCron:0 0 2 * * *}")
    public void runAutoLifecycle() {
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
        storageGovernanceService.captureSnapshot("auto", "periodic");
        Map<String, Object> overview = storageGovernanceService.getStorageOverview();
        Object riskObj = overview.get("storageRisk");
        if (!(riskObj instanceof Map<?, ?> risk)) {
            return;
        }

        Object levelValue = risk.get("level");
        String level = levelValue == null ? "HEALTHY" : String.valueOf(levelValue);
        Object usageRate = risk.get("dockerWslUsageRate");
        Object usedBytes = risk.get("dockerWslUsedBytes");
        if ("CRITICAL".equalsIgnoreCase(level)) {
            log.error("Storage risk CRITICAL: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
        } else if ("WARN".equalsIgnoreCase(level)) {
            log.warn("Storage risk WARN: dockerWslUsedBytes={}, usageRate={}", usedBytes, usageRate);
        }
    }
}
