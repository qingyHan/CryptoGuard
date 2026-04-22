package com.crypto.api.service;

import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StorageGovernanceSchedulerTest {

    @Mock
    private StorageGovernanceService storageGovernanceService;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void captureSnapshotShouldInvokeServiceAndReadUnknownRiskOverview() {
        StorageGovernanceProperties properties = new StorageGovernanceProperties();
        StorageGovernanceScheduler scheduler = new StorageGovernanceScheduler(
                storageGovernanceService,
                properties,
                immediateCoordinator);

        when(storageGovernanceService.getStorageOverview()).thenReturn(Map.of(
                "storageRisk", Map.of(
                        "level", "UNKNOWN",
                        "reason", "docker-audit-report-missing",
                        "dockerWslUsedBytes", 0L,
                        "dockerWslUsageRate", BigDecimal.ZERO)));

        scheduler.captureSnapshot();

        verify(storageGovernanceService).captureSnapshotIfAbsent(
                eq("auto"),
                eq("periodic"),
                argThat(ts -> {
                    assertNotNull(ts);
                    assertEquals(0, ts.getSecond());
                    assertEquals(0, ts.getNano());
                    return ts.getMinute() % 5 == 0;
                }));
        verify(storageGovernanceService).getStorageOverview();
    }

    @Test
    void runAutoLifecycleShouldRetryFailedExecutionWithinConfiguredBudget() {
        StorageGovernanceProperties properties = new StorageGovernanceProperties();
        properties.setMaxRetries(1);
        StorageGovernanceScheduler scheduler = new StorageGovernanceScheduler(
                storageGovernanceService,
                properties,
                immediateCoordinator);

        when(storageGovernanceService.triggerLifecycleJob(anyString(), anyString(), anyLong(), anyBoolean(), anyBoolean()))
                .thenReturn(LifecycleJobRun.builder().status("FAILED").build())
                .thenReturn(LifecycleJobRun.builder().status("SUCCESS").build());

        scheduler.runAutoLifecycle();

        verify(storageGovernanceService, times(2))
                .triggerLifecycleJob("RETENTION_CYCLE", "auto", 0L, false, false);
    }
}
