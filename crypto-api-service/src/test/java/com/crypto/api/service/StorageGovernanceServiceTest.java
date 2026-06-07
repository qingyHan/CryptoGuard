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
import static org.junit.jupiter.api.Assertions.assertTrue;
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
    void getStorageOverviewShouldReturnUnknownRiskOnlyWhenVolumePathMissing() {
        // 无审计文件 + 数据卷路径不存在 → 才 UNKNOWN（跨平台主源不可探测）。
        StorageGovernanceService service = buildService(
                tempDir.resolve("missing-report.json"),
                tempDir.resolve("no-such-volume").toString());

        Map<String, Object> overview = service.getStorageOverview();
        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) overview.get("storageRisk");

        assertEquals("UNKNOWN", risk.get("level"));
        assertEquals("data-volume-path-missing", risk.get("reason"));
        assertEquals("UNAVAILABLE", risk.get("auditReportStatus"));
    }

    @Test
    void getStorageOverviewShouldReportRealVolumeUsageWhenNoAuditFile() {
        // 无审计文件 + 数据卷指向真实存在目录 → JVM 原生探测出真实占用，不再 UNKNOWN。
        // 阈值设高（warn 0.999/critical 0.9999），真实磁盘几乎不可能越线 → HEALTHY 确定性成立。
        StorageGovernanceService service = buildService(
                tempDir.resolve("missing-report.json"),
                tempDir.toString(),
                0.999,
                0.9999);

        Map<String, Object> overview = service.getStorageOverview();
        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) overview.get("storageRisk");

        assertEquals("HEALTHY", risk.get("level"));
        assertEquals("READY", risk.get("auditReportStatus"));
        assertEquals("filesystem", risk.get("volumeSource"));
        // 真实文件系统 total>0 且 used>=0
        assertTrue(((Number) risk.get("dockerWslTotalBytes")).longValue() > 0L);
        assertTrue(((Number) risk.get("dockerWslUsedBytes")).longValue() >= 0L);
    }

    @Test
    void getStorageOverviewShouldUseAuditReportAsOverrideWhenPresent() throws Exception {
        // 存在可读审计文件 → 作为 override 叠加，复现 Docker-WSL 富遥测（rate 0.95 → CRITICAL）。
        Path report = tempDir.resolve("docker-audit.json");
        Files.writeString(report, """
                {
                  "dockerWslBytes": 950,
                  "dockerWslTotalBytes": 1000,
                  "dockerWslUsageRate": 0.95,
                  "kafkaBytes": 128
                }
                """);

        StorageGovernanceService service = buildService(report, tempDir.toString(), 0.70, 0.85, true);

        Map<String, Object> overview = service.getStorageOverview();
        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) overview.get("storageRisk");

        assertEquals("CRITICAL", risk.get("level"));
        assertEquals("data-volume-over-critical-threshold", risk.get("reason"));
        assertEquals("READY", risk.get("auditReportStatus"));
        assertEquals("audit-report", risk.get("volumeSource"));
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

    private StorageGovernanceService buildService(Path auditReportPath, String dataVolumePath) {
        return buildService(auditReportPath, dataVolumePath, 0.70, 0.85, false);
    }

    private StorageGovernanceService buildService(Path auditReportPath, String dataVolumePath,
            double warnRate, double criticalRate) {
        return buildService(auditReportPath, dataVolumePath, warnRate, criticalRate, false);
    }

    private StorageGovernanceService buildService(Path auditReportPath, String dataVolumePath,
            double warnRate, double criticalRate, boolean auditOverride) {
        StorageGovernanceProperties properties = new StorageGovernanceProperties();
        properties.setDockerAuditReportPath(auditReportPath.toString());
        properties.setDataVolumePath(dataVolumePath);
        properties.setDockerAuditOverrideEnabled(auditOverride);
        // bytes 阈值禁用，仅按使用率判定，避免真实磁盘字节数干扰确定性断言。
        properties.setDockerWslWarnBytes(0L);
        properties.setDockerWslCriticalBytes(0L);
        properties.setRiskAlertEnabled(true);
        properties.setDockerWslWarnRate(warnRate);
        properties.setDockerWslCriticalRate(criticalRate);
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
