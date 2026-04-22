package com.crypto.api.service;

import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.repository.DataRetentionPolicyMapper;
import com.crypto.api.repository.LifecycleJobRunMapper;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.repository.StorageUsageSnapshotMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StorageGovernanceServiceTest {

    @Mock
    private DataRetentionPolicyMapper dataRetentionPolicyMapper;

    @Mock
    private LifecycleJobRunMapper lifecycleJobRunMapper;

    @Mock
    private StorageUsageSnapshotMapper storageUsageSnapshotMapper;

    @Mock
    private StorageStatsRepository storageStatsRepository;

    @Mock
    private JdbcTemplate mysqlJdbcTemplate;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @TempDir
    Path tempDir;

    @Test
    void getStorageOverviewShouldReturnUnknownRiskWhenAuditReportMissing() {
        StorageGovernanceService service = buildService(tempDir.resolve("missing-report.json"));

        Map<String, Object> overview = service.getStorageOverview();
        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) overview.get("storageRisk");

        assertEquals("UNKNOWN", risk.get("level"));
        assertEquals("docker-audit-report-missing", risk.get("reason"));
        assertEquals("MISSING_FILE", risk.get("auditReportStatus"));
    }

    @Test
    void getStorageOverviewShouldReturnCriticalRiskWhenAuditReportExceedsThreshold() throws Exception {
        Path report = tempDir.resolve("docker-audit.json");
        Files.writeString(report, """
                {
                  "dockerWslBytes": 950,
                  "dockerWslTotalBytes": 1000,
                  "dockerWslUsageRate": 0.95,
                  "kafkaBytes": 128
                }
                """);

        StorageGovernanceService service = buildService(report);

        Map<String, Object> overview = service.getStorageOverview();
        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) overview.get("storageRisk");

        assertEquals("CRITICAL", risk.get("level"));
        assertEquals("docker-wsl-over-critical-threshold", risk.get("reason"));
        assertEquals("READY", risk.get("auditReportStatus"));
    }

    @Test
    void captureSnapshotIfAbsentShouldSkipDuplicateBucketInsert() {
        StorageGovernanceProperties properties = new StorageGovernanceProperties();
        properties.setDockerAuditReportPath(tempDir.resolve("missing-report.json").toString());
        properties.setLakehouseOdsPath(tempDir.resolve("lakehouse-ods").toString());
        properties.setLakehouseDwdPath(tempDir.resolve("lakehouse-dwd").toString());
        properties.setLakehouseParquetPath(tempDir.resolve("lakehouse-parquet").toString());

        StorageGovernanceService service = new StorageGovernanceService(
                dataRetentionPolicyMapper,
                lifecycleJobRunMapper,
                storageUsageSnapshotMapper,
                storageStatsRepository,
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                properties);
        LocalDateTime bucketTs = LocalDateTime.of(2026, 4, 20, 19, 35, 0);
        when(storageUsageSnapshotMapper.selectOne(any()))
                .thenReturn(com.crypto.api.entity.StorageUsageSnapshot.builder()
                        .id(1L)
                        .ts(bucketTs)
                        .build());

        service.captureSnapshotIfAbsent("auto", "periodic", bucketTs);

        verify(storageUsageSnapshotMapper, never()).insert(any());
    }

    private StorageGovernanceService buildService(Path auditReportPath) {
        StorageGovernanceProperties properties = new StorageGovernanceProperties();
        properties.setDockerAuditReportPath(auditReportPath.toString());
        properties.setRiskAlertEnabled(true);
        properties.setDockerWslWarnRate(0.70);
        properties.setDockerWslCriticalRate(0.85);
        properties.setLakehouseOdsPath(tempDir.resolve("lakehouse-ods").toString());
        properties.setLakehouseDwdPath(tempDir.resolve("lakehouse-dwd").toString());
        properties.setLakehouseParquetPath(tempDir.resolve("lakehouse-parquet").toString());

        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(List.of());
        when(lifecycleJobRunMapper.selectOne(any())).thenReturn(null);
        when(storageUsageSnapshotMapper.selectOne(any())).thenReturn(null);
        when(storageStatsRepository.queryTableStorageStats(anyList())).thenReturn(List.of());
        when(mysqlJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);

        return new StorageGovernanceService(
                dataRetentionPolicyMapper,
                lifecycleJobRunMapper,
                storageUsageSnapshotMapper,
                storageStatsRepository,
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                properties);
    }
}
