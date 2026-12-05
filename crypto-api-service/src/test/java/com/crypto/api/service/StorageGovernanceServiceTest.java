package com.crypto.api.service;

import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.DataRetentionPolicy;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.entity.StorageUsageSnapshot;
import com.crypto.api.repository.DataRetentionPolicyMapper;
import com.crypto.api.repository.LifecycleJobRunMapper;
import com.crypto.api.repository.StorageUsageSnapshotMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StorageGovernanceServiceTest {

    @BeforeEach
    void allowAuditWrites() {
        lenient().when(lifecycleJobRunMapper.insert(any(LifecycleJobRun.class))).thenReturn(1);
        lenient().when(lifecycleJobRunMapper.updateById(any(LifecycleJobRun.class))).thenReturn(1);
        lenient().when(lifecycleJobRunMapper.update(any(LifecycleJobRun.class), any())).thenReturn(1);
        lenient().when(storageUsageSnapshotMapper.insert(any(StorageUsageSnapshot.class))).thenReturn(1);
    }

    @Mock
    private DataRetentionPolicyMapper dataRetentionPolicyMapper;

    @Mock
    private LifecycleJobRunMapper lifecycleJobRunMapper;

    @Mock
    private StorageUsageSnapshotMapper storageUsageSnapshotMapper;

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
        when(lifecycleJobRunMapper.selectOne(any())).thenReturn(LifecycleJobRun.builder()
                .jobId("synthetic-recovered").status("SUCCESS").bytesBefore(1000L).bytesAfter(800L).attemptCount(2).build());

        Map<String, Object> overview = service.getStorageOverview();
        Map<?, ?> risk = (Map<?, ?>) overview.get("storageRisk");

        assertEquals("UNKNOWN", risk.get("level"));
        assertEquals("data-volume-path-missing", risk.get("reason"));
        assertEquals("UNAVAILABLE", risk.get("auditReportStatus"));
        assertNull(overview.get("dockerWslBytes"));
        assertNull(risk.get("volumeUsedBytes"));
        assertNull(risk.get("volumeTotalBytes"));
        assertNull(risk.get("volumeUsageRate"));
        Map<?, ?> job = (Map<?, ?>) overview.get("latestJob");
        assertEquals(1000L, job.get("bytesBefore"));
        assertEquals(800L, job.get("bytesAfter"));
        assertEquals(2, job.get("attemptCount"));
    }

    @Test
    void getStorageOverviewShouldReportRealVolumeUsageWhenNoAuditFile() {
        // 无审计文件 + 数据卷指向真实存在目录 → JVM 原生探测出真实占用，不再 UNKNOWN。
        // 阈值设高（warn 0.999/critical 0.9999），真实磁盘几乎不可能越线 → HEALTHY 确定性成立。
        StorageGovernanceService service = buildService(
                tempDir.resolve("missing-report.json"),
                tempDir.toString(),
                0.999,
                0.9999,
                true);

        Map<String, Object> overview = service.getStorageOverview();
        Map<?, ?> risk = (Map<?, ?>) overview.get("storageRisk");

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
        Map<?, ?> risk = (Map<?, ?>) overview.get("storageRisk");

        assertEquals("CRITICAL", risk.get("level"));
        assertEquals("data-volume-over-critical-threshold", risk.get("reason"));
        assertEquals("READY", risk.get("auditReportStatus"));
        assertEquals("audit-report", risk.get("volumeSource"));
    }

    @Test
    void getStorageOverviewShouldKeepAuditZeroWhenReportChangesDuringOverview() throws Exception {
        Path report = tempDir.resolve("docker-audit.json");
        Files.writeString(report, """
                {
                  "schemaVersion": 2,
                  "dockerWslUsedBytes": 0,
                  "dockerWslBytes": 42,
                  "dockerWslTotalBytes": 1000,
                  "dockerWslUsageRate": 0,
                  "kafkaBytes": 0
                }
                """);
        Path kafkaLogs = Files.createDirectory(tempDir.resolve("kafka"));
        Files.writeString(kafkaLogs.resolve("log"), "data");
        StorageGovernanceService service = buildService(report, tempDir.toString(), 0.70, 0.85, true,
                properties -> properties.setKafkaLogDir(kafkaLogs.toString()));
        when(storageUsageSnapshotMapper.selectOne(any())).thenAnswer(invocation -> {
            Files.writeString(report, """
                    {"schemaVersion": 2, "dockerWslUsedBytes": 990, "dockerWslTotalBytes": 1000}
                    """);
            return null;
        });

        Map<String, Object> overview = service.getStorageOverview();
        Map<?, ?> risk = (Map<?, ?>) overview.get("storageRisk");

        assertEquals(0L, overview.get("kafkaBytes"));
        assertEquals(0L, overview.get("dockerWslBytes"));
        assertEquals("HEALTHY", risk.get("level"));
        assertEquals(0L, risk.get("dockerWslUsedBytes"));
        assertEquals(0L, risk.get("volumeUsedBytes"));
        assertEquals(1000L, risk.get("volumeTotalBytes"));
        assertEquals(new BigDecimal("0.0000"), risk.get("volumeUsageRate"));
        assertEquals(risk.get("volumeUsageRate"), risk.get("dockerWslUsageRate"));
    }

    @Test
    void getStorageOverviewAndSnapshotShouldKeepLegacyPartialAuditReadings() throws Exception {
        Path report = tempDir.resolve("docker-audit.json");
        Files.writeString(report, """
                {
                  "dockerWslUsedBytes": 0,
                  "dockerWslBytes": 900,
                  "dockerWslTotalBytes": 0,
                  "dockerWslUsageRate": 0,
                  "kafkaBytes": 0
                }
                """);
        StorageGovernanceService service = buildService(report, tempDir.toString(), 0.70, 0.85, true);

        Map<String, Object> overview = service.getStorageOverview();
        Map<?, ?> risk = (Map<?, ?>) overview.get("storageRisk");
        StorageUsageSnapshot snapshot = service.captureSnapshot("manual", "partial audit");

        assertNull(overview.get("kafkaBytes"));
        assertEquals(900L, overview.get("dockerWslBytes"));
        assertEquals(900L, snapshot.getDockerWslBytes());
        assertNull(snapshot.getKafkaBytes());
        assertEquals("UNKNOWN", risk.get("level"));
        assertEquals("data-volume-usage-incomplete", risk.get("reason"));
        assertEquals("READY", risk.get("auditReportStatus"));
        assertEquals("audit-report", risk.get("volumeSource"));
        assertEquals(900L, risk.get("volumeUsedBytes"));
        assertNull(risk.get("volumeTotalBytes"));
        assertNull(risk.get("volumeUsageRate"));
        assertNull(risk.get("dockerWslTotalBytes"));
        assertNull(risk.get("dockerWslUsageRate"));
    }

    @ParameterizedTest
    @CsvSource({
            "1000, WARN, data-volume-over-warn-threshold",
            "900, CRITICAL, data-volume-over-critical-threshold"
    })
    void getStorageOverviewShouldHonorKnownByteThresholdWhenRateIsUnknown(long criticalBytes,
            String expectedLevel, String expectedReason) throws Exception {
        Path report = tempDir.resolve("docker-audit.json");
        Files.writeString(report, """
                {"schemaVersion": 2, "dockerWslUsedBytes": 900, "dockerWslTotalBytes": null}
                """);
        StorageGovernanceService service = buildService(report, tempDir.toString(), 0.70, 0.85, true, properties -> {
            properties.setDockerWslWarnBytes(800L);
            properties.setDockerWslCriticalBytes(criticalBytes);
        });

        Map<?, ?> risk = (Map<?, ?>) service.getStorageOverview().get("storageRisk");

        assertEquals(expectedLevel, risk.get("level"));
        assertEquals(expectedReason, risk.get("reason"));
        assertNull(risk.get("volumeUsageRate"));
    }

    @Test
    void getStorageOverviewShouldUseValidFallbackReadingsForMalformedAuditFields() throws Exception {
        Path report = tempDir.resolve("docker-audit.json");
        Files.writeString(report, """
                {
                  "schemaVersion": 2,
                  "dockerWslUsedBytes": 1.5,
                  "dockerWslBytes": 950,
                  "dockerWslTotalBytes": 1000,
                  "dockerWslUsageRate": "NaN",
                  "kafkaBytes": -3
                }
                """);
        Path kafkaLogs = Files.createDirectory(tempDir.resolve("kafka"));
        Files.writeString(kafkaLogs.resolve("log"), "data");
        StorageGovernanceService service = buildService(report, tempDir.toString(), 0.70, 0.85, true,
                properties -> properties.setKafkaLogDir(kafkaLogs.toString()));

        Map<String, Object> overview = service.getStorageOverview();
        Map<?, ?> risk = (Map<?, ?>) overview.get("storageRisk");

        assertEquals(4L, overview.get("kafkaBytes"));
        assertEquals(950L, overview.get("dockerWslBytes"));
        assertEquals("CRITICAL", risk.get("level"));
        assertEquals(new BigDecimal("0.9500"), risk.get("volumeUsageRate"));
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
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                properties, jobStore());
        LocalDateTime bucketTs = LocalDateTime.of(2026, 4, 20, 19, 35, 0);
        when(storageUsageSnapshotMapper.selectOne(any()))
                .thenReturn(com.crypto.api.entity.StorageUsageSnapshot.builder()
                        .id(1L)
                        .ts(bucketTs)
                        .build());

        service.captureSnapshotIfAbsent("auto", "periodic", bucketTs);

        verify(storageUsageSnapshotMapper, never()).insert((StorageUsageSnapshot) any());
    }

    @Test
    void databaseCountsMustNotBecomeReclaimedBytesInPreviewOrCleanup() {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        var policy = com.crypto.api.entity.DataRetentionPolicy.builder()
                .layer("MYSQL_API_AUDIT_LOGS").ttlDays(30).enabled(1).build();
        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(List.of(policy));
        when(mysqlJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(1000L);
        when(mysqlJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object.class))).thenReturn(500L);
        var preview = service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, true);
        assertEquals("RETENTION_PREVIEW", preview.getJobType());
        assertEquals(0L, preview.getReclaimedBytes());
        verify(mysqlJdbcTemplate, never()).update(anyString(), any(Object.class));
        var cleanup = service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, false);
        assertEquals(0L, cleanup.getReclaimedBytes());
    }

    @Test
    void completionWriteFailurePropagatesAfterIntentWasPersisted() {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        when(lifecycleJobRunMapper.update(any(LifecycleJobRun.class), any())).thenAnswer(call -> {
            LifecycleJobRun run = call.getArgument(0);
            if ("RUNNING".equals(run.getStatus())) return 1;
            throw new DataAccessResourceFailureException("synthetic completion failure");
        });
        assertThrows(DataAccessResourceFailureException.class,
                () -> service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, true));
        verify(lifecycleJobRunMapper).insert(any(LifecycleJobRun.class));
    }

    /** 迁移里写入 data_retention_policies 的全部层（INSERT 的 VALUES 元组首项）。 */
    private static java.util.Set<String> seededLayers() throws java.io.IOException {
        java.util.Set<String> layers = new java.util.TreeSet<>();
        java.util.regex.Pattern insert = java.util.regex.Pattern.compile(
                "INSERT\\s+(?:IGNORE\\s+)?INTO\\s+data_retention_policies[^;]*?VALUES(.*?);",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);
        java.util.regex.Pattern layer = java.util.regex.Pattern.compile("\\(\\s*'([A-Z0-9_]+)'");
        try (var files = java.nio.file.Files.list(java.nio.file.Path.of("..", "docker", "mysql", "migrations"))) {
            for (java.nio.file.Path file : files.filter(path -> path.toString().endsWith(".sql")).toList()) {
                var statements = insert.matcher(java.nio.file.Files.readString(file));
                while (statements.find()) {
                    var values = layer.matcher(statements.group(1));
                    while (values.find()) {
                        layers.add(values.group(1));
                    }
                }
            }
        }
        return layers;
    }

    @Test
    void everySeededPolicyCanDispatchAnIsolatedPreview() throws Exception {
        java.util.Set<String> seeded = seededLayers();
        assertTrue(seeded.contains("MYSQL_ALERT_RECORDS"), "解析到了种子");
        var properties = new StorageGovernanceProperties();
        properties.setLakehouseOdsPath(tempDir.resolve("ods").toString());
        properties.setLakehouseDwdPath(tempDir.resolve("dwd").toString());
        properties.setLakehouseParquetPath(tempDir.resolve("parquet").toString());
        var policies = seeded.stream().map(layer -> DataRetentionPolicy.builder()
                .layer(layer).ttlDays(30).enabled(1).build()).toList();
        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(policies);
        when(mysqlJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, properties, jobStore());

        var run = service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, true);

        assertEquals("SUCCESS", run.getStatus(), run.getErrorSummary());
        verify(mysqlJdbcTemplate, never()).update(anyString(), any(Object.class));
        verify(clickHouseJdbcTemplate, never()).update(anyString(), any(Object.class));
    }

    @Test
    void anEnabledPolicyWithoutATableFailsTheJobInsteadOfDoingNothing() {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        var policy = DataRetentionPolicy.builder().layer("CLICKHOUSE_NO_SUCH_TABLE").ttlDays(30).enabled(1).build();
        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(List.of(policy));
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);

        var preview = service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, true);

        assertEquals("FAILED", preview.getStatus());
        assertEquals("CLICKHOUSE_NO_SUCH_TABLE: IllegalStateException", preview.getErrorSummary());
    }

    @Test
    void clickHousePreviewUsesSecondPrecisionAndSanitizedFailureSummary() {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        var policy = DataRetentionPolicy.builder().layer("CLICKHOUSE_KLINE_DATA").ttlDays(30).enabled(1).build();
        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(List.of(policy));
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object.class)))
                .thenThrow(new IllegalStateException("private database details ".repeat(100)));
        var preview = service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, true);
        assertEquals("FAILED", preview.getStatus());
        assertEquals("CLICKHOUSE_KLINE_DATA: IllegalStateException", preview.getErrorSummary());
        verify(clickHouseJdbcTemplate).queryForObject(anyString(), eq(Long.class),
                org.mockito.ArgumentMatchers.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"));
        verify(clickHouseJdbcTemplate, never()).update(anyString(), any(Object.class));
    }

    @ParameterizedTest
    @CsvSource({
            "CLICKHOUSE_ADS_FEATURE_SNAPSHOT_1M, ads_feature_snapshot_1m, ads_feature_publication, feature_ts, true",
            "CLICKHOUSE_ADS_FEATURE_SNAPSHOT_1M, ads_feature_snapshot_1m, ads_feature_publication, feature_ts, false",
            "CLICKHOUSE_ADS_MODEL_SIGNAL_1M, ads_model_signal_1m, ads_model_decision_publication, decision_ts, true",
            "CLICKHOUSE_ADS_MODEL_SIGNAL_1M, ads_model_signal_1m, ads_model_decision_publication, decision_ts, false"
    })
    void retentionUsesOneCutoffForFactsThenPublicationReceipts(
            String layer, String facts, String publications, String publicationTime, boolean dryRun) {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        var policy = DataRetentionPolicy.builder().layer(layer).ttlDays(30).enabled(1).build();
        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(List.of(policy));
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        var cutoffs = org.mockito.ArgumentCaptor.forClass(Object.class);

        var run = service.triggerLifecycleJob("RETENTION_CYCLE", "manual", 1L, true, dryRun);

        assertEquals("SUCCESS", run.getStatus());
        var ordered = org.mockito.Mockito.inOrder(clickHouseJdbcTemplate);
        if (dryRun) {
            ordered.verify(clickHouseJdbcTemplate).queryForObject(eq("SELECT count() FROM " + facts + " WHERE ts < ?"),
                    eq(Long.class), cutoffs.capture());
            ordered.verify(clickHouseJdbcTemplate).queryForObject(eq("SELECT count() FROM " + publications + " WHERE " + publicationTime + " < ?"),
                    eq(Long.class), cutoffs.capture());
            verify(clickHouseJdbcTemplate, never()).update(anyString(), any(Object.class));
        } else {
            ordered.verify(clickHouseJdbcTemplate).update(
                    eq("ALTER TABLE " + facts + " DELETE WHERE ts < ? SETTINGS mutations_sync = 1"), cutoffs.capture());
            ordered.verify(clickHouseJdbcTemplate).update(
                    eq("ALTER TABLE " + publications + " DELETE WHERE " + publicationTime + " < ? SETTINGS mutations_sync = 1"),
                    cutoffs.capture());
        }
        assertEquals(2, cutoffs.getAllValues().size());
        assertEquals(cutoffs.getAllValues().getFirst(), cutoffs.getAllValues().getLast());
    }

    @Test
    void missingMeasurementsRemainUnknownAndVolumeIsNotDoubleCounted() {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        when(mysqlJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(100L);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(200L);
        var overview = service.getStorageOverview();
        assertEquals(300L, overview.get("totalBytes"));
        org.junit.jupiter.api.Assertions.assertNull(overview.get("kafkaBytes"));
        assertEquals(false, overview.get("totalComplete"));
        org.junit.jupiter.api.Assertions.assertNull(overview.get("growthRate"));
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class)))
                .thenThrow(new IllegalStateException("unreachable"));
        org.junit.jupiter.api.Assertions.assertNull(service.getStorageOverview().get("clickhouseBytes"));
    }

    @Test
    void policyUpdateDoesNotPretendToApplyDatabaseDdl() {
        var service = new StorageGovernanceService(dataRetentionPolicyMapper, lifecycleJobRunMapper,
                storageUsageSnapshotMapper, mysqlJdbcTemplate, clickHouseJdbcTemplate, new StorageGovernanceProperties(), jobStore());
        var policy = com.crypto.api.entity.DataRetentionPolicy.builder().id(1L)
                .layer("CLICKHOUSE_ODS_TRADE_RAW").ttlDays(30).enabled(1).build();
        when(dataRetentionPolicyMapper.selectById(1L)).thenReturn(policy);
        service.updatePolicy(1L, 14, null, null, null, true, 1L);
        assertEquals(14, policy.getTtlDays());
        verify(clickHouseJdbcTemplate, never()).execute(anyString());
        org.junit.jupiter.api.Assertions.assertThrows(com.crypto.api.exception.BusinessException.class,
                () -> service.updatePolicy(1L, 14, "zstd", null, null, true, 1L));
    }

    private StorageLifecycleJobStore jobStore() {
        return new StorageLifecycleJobStore(lifecycleJobRunMapper, storageUsageSnapshotMapper,
                mock(PlatformTransactionManager.class), new StorageGovernanceProperties());
    }

    private StorageGovernanceService buildService(Path auditReportPath, String dataVolumePath) {
        return buildService(auditReportPath, dataVolumePath, 0.70, 0.85, false);
    }

    private StorageGovernanceService buildService(Path auditReportPath, String dataVolumePath,
            double warnRate, double criticalRate, boolean auditOverride) {
        return buildService(auditReportPath, dataVolumePath, warnRate, criticalRate, auditOverride, ignored -> {});
    }

    private StorageGovernanceService buildService(Path auditReportPath, String dataVolumePath,
            double warnRate, double criticalRate, boolean auditOverride, Consumer<StorageGovernanceProperties> configure) {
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
        configure.accept(properties);

        when(dataRetentionPolicyMapper.selectList(any())).thenReturn(List.of());
        when(lifecycleJobRunMapper.selectOne(any())).thenReturn(null);
        when(storageUsageSnapshotMapper.selectOne(any())).thenReturn(null);
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        when(mysqlJdbcTemplate.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);

        return new StorageGovernanceService(
                dataRetentionPolicyMapper,
                lifecycleJobRunMapper,
                storageUsageSnapshotMapper,
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                properties, jobStore());
    }
}
