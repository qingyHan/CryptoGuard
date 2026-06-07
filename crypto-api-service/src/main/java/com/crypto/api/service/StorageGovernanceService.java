package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.DataRetentionPolicy;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.entity.StorageUsageSnapshot;
import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.repository.DataRetentionPolicyMapper;
import com.crypto.api.repository.LifecycleJobRunMapper;
import com.crypto.api.repository.StorageUsageSnapshotMapper;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 存储治理服务
 */
@Slf4j
@Service
public class StorageGovernanceService {

    private static final DateTimeFormatter JOB_ID_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private static final String JOB_STATUS_RUNNING = "RUNNING";
    private static final String JOB_STATUS_SUCCESS = "SUCCESS";
    private static final String JOB_STATUS_FAILED = "FAILED";
    private static final String JOB_TYPE_RETENTION_CYCLE = "RETENTION_CYCLE";
    private static final Set<String> JOB_STATUS_ACTIVE_OR_DONE = Set.of(JOB_STATUS_RUNNING, JOB_STATUS_SUCCESS);

    private static final List<String> CLICKHOUSE_TRACKED_TABLES = List.of(
            "trade_details",
            "kline_data",
            "ods_trade_raw",
            "dwd_trade_norm",
            "dws_fused_ticker_1s",
            "dws_kline_1m",
            "ads_feature_snapshot_1m",
            "ads_model_signal_1m",
            "ads_model_signal_active_1m",
            "ads_model_drift_1h",
            "ads_signal_outcome_eval_1m",
            "ads_dq_event_quarantine",
            "ads_dq_metrics_1m",
            "ads_source_health_1m");

    private final DataRetentionPolicyMapper dataRetentionPolicyMapper;
    private final LifecycleJobRunMapper lifecycleJobRunMapper;
    private final StorageUsageSnapshotMapper storageUsageSnapshotMapper;
    private final StorageStatsRepository storageStatsRepository;
    private final JdbcTemplate mysqlJdbcTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final StorageGovernanceProperties properties;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public StorageGovernanceService(DataRetentionPolicyMapper dataRetentionPolicyMapper,
            LifecycleJobRunMapper lifecycleJobRunMapper,
            StorageUsageSnapshotMapper storageUsageSnapshotMapper,
            StorageStatsRepository storageStatsRepository,
            @Qualifier("mysqlJdbcTemplate") JdbcTemplate mysqlJdbcTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            StorageGovernanceProperties properties) {
        this.dataRetentionPolicyMapper = dataRetentionPolicyMapper;
        this.lifecycleJobRunMapper = lifecycleJobRunMapper;
        this.storageUsageSnapshotMapper = storageUsageSnapshotMapper;
        this.storageStatsRepository = storageStatsRepository;
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.properties = properties;
    }

    public List<DataRetentionPolicy> listPolicies() {
        LambdaQueryWrapper<DataRetentionPolicy> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByAsc(DataRetentionPolicy::getLayer);
        return dataRetentionPolicyMapper.selectList(wrapper);
    }

    @Transactional
    public DataRetentionPolicy updatePolicy(Long id,
            Integer ttlDays,
            String compressCodec,
            Boolean archiveEnabled,
            String activeWindow,
            Boolean enabled,
            Long updatedBy) {
        DataRetentionPolicy policy = dataRetentionPolicyMapper.selectById(id);
        if (policy == null) {
            return null;
        }
        if (ttlDays != null && ttlDays > 0) {
            policy.setTtlDays(ttlDays);
        }
        if (compressCodec != null && !compressCodec.isBlank()) {
            policy.setCompressCodec(compressCodec.trim().toLowerCase());
        }
        if (archiveEnabled != null) {
            policy.setArchiveEnabled(Boolean.TRUE.equals(archiveEnabled) ? 1 : 0);
        }
        if (activeWindow != null && !activeWindow.isBlank()) {
            policy.setActiveWindow(activeWindow.trim());
        }
        if (enabled != null) {
            policy.setEnabled(Boolean.TRUE.equals(enabled) ? 1 : 0);
        }
        policy.setUpdatedBy(updatedBy == null ? 0L : updatedBy);
        policy.setUpdatedAt(DateTimeUtil.nowUtc());
        dataRetentionPolicyMapper.updateById(policy);

        if (policy.getLayer() != null && policy.getLayer().startsWith("CLICKHOUSE_")) {
            try {
                applyClickHouseTtl(policy);
            } catch (Exception ex) {
                log.warn("Apply ClickHouse TTL failed, layer={}, err={}", policy.getLayer(), ex.getMessage());
            }
        }
        return policy;
    }

    public LifecycleJobRun getJob(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return null;
        }
        LambdaQueryWrapper<LifecycleJobRun> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(LifecycleJobRun::getJobId, jobId).last("LIMIT 1");
        return lifecycleJobRunMapper.selectOne(wrapper);
    }

    @Transactional
    public LifecycleJobRun triggerLifecycleJob(String jobType,
            String triggerMode,
            Long createdBy,
            boolean force,
            boolean dryRun) {
        String normalizedJobType = normalizeJobType(jobType);
        String normalizedTrigger = normalizeTriggerMode(triggerMode);
        LocalDateTime now = DateTimeUtil.nowUtc();

        if (!force) {
            LifecycleJobRun existing = findTodayJob(normalizedJobType);
            if (existing != null) {
                return existing;
            }
        }

        LifecycleJobRun run = LifecycleJobRun.builder()
                .jobId(generateJobId())
                .jobType(normalizedJobType)
                .triggerMode(normalizedTrigger)
                .status(JOB_STATUS_RUNNING)
                .startAt(now)
                .createdBy(createdBy)
                .createdAt(now)
                .updatedAt(now)
                .build();
        lifecycleJobRunMapper.insert(run);

        UsageSnapshot before = collectUsageSnapshot();
        run.setBytesBefore(before.totalBytes());
        run.setUpdatedAt(DateTimeUtil.nowUtc());
        lifecycleJobRunMapper.updateById(run);

        List<String> errors = new ArrayList<>();
        long reclaimedBytesByDeletion = 0L;
        try {
            List<DataRetentionPolicy> enabledPolicies = listEnabledPolicies();
            for (DataRetentionPolicy policy : enabledPolicies) {
                if (policy == null || policy.getLayer() == null || policy.getTtlDays() == null) {
                    continue;
                }
                try {
                    reclaimedBytesByDeletion += applyPolicy(policy, dryRun);
                } catch (Exception ex) {
                    errors.add(policy.getLayer() + ": " + ex.getMessage());
                }
            }

            UsageSnapshot after = collectUsageSnapshot();
            run.setBytesAfter(after.totalBytes());
            long reclaimed = Math.max(0L, run.getBytesBefore() - run.getBytesAfter());
            if (reclaimed == 0L && reclaimedBytesByDeletion > 0L) {
                reclaimed = reclaimedBytesByDeletion;
            }
            run.setReclaimedBytes(reclaimed);
            run.setEndAt(DateTimeUtil.nowUtc());
            run.setStatus(errors.isEmpty() ? JOB_STATUS_SUCCESS : JOB_STATUS_FAILED);
            run.setErrorSummary(errors.isEmpty() ? null : String.join("; ", errors));
            run.setUpdatedAt(DateTimeUtil.nowUtc());
            lifecycleJobRunMapper.updateById(run);

            if (properties.isSnapshotEnabled()) {
                saveSnapshot(after, buildSnapshotMetadata(normalizedTrigger, run.getJobId()));
            }
        } catch (Exception ex) {
            run.setStatus(JOB_STATUS_FAILED);
            run.setEndAt(DateTimeUtil.nowUtc());
            run.setErrorSummary(ex.getMessage());
            run.setUpdatedAt(DateTimeUtil.nowUtc());
            lifecycleJobRunMapper.updateById(run);
            log.error("Lifecycle job failed: {}", ex.getMessage(), ex);
        }

        return run;
    }

    public Map<String, Object> getStorageOverview() {
        UsageSnapshot usage = collectUsageSnapshot();
        StorageUsageSnapshot latest = latestSnapshot();
        long previousTotal = latest == null ? 0L : sumBytes(latest);
        BigDecimal growthRate = calculateGrowthRate(previousTotal, usage.totalBytes());

        Map<String, Object> policyStats = new LinkedHashMap<>();
        List<DataRetentionPolicy> policies = listPolicies();
        long enabledPolicies = policies.stream().filter(p -> p != null && Objects.equals(p.getEnabled(), 1)).count();
        policyStats.put("total", policies.size());
        policyStats.put("enabled", enabledPolicies);

        LifecycleJobRun latestJob = latestJob();
        Map<String, Object> latestJobInfo = new LinkedHashMap<>();
        if (latestJob != null) {
            latestJobInfo.put("jobId", latestJob.getJobId());
            latestJobInfo.put("jobType", latestJob.getJobType());
            latestJobInfo.put("status", latestJob.getStatus());
            latestJobInfo.put("triggerMode", latestJob.getTriggerMode());
            latestJobInfo.put("startAt", latestJob.getStartAt());
            latestJobInfo.put("endAt", latestJob.getEndAt());
            latestJobInfo.put("reclaimedBytes", latestJob.getReclaimedBytes());
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mysqlBytes", usage.mysqlBytes());
        payload.put("clickhouseBytes", usage.clickhouseBytes());
        payload.put("kafkaBytes", usage.kafkaBytes());
        payload.put("lakehouseBytes", usage.lakehouseBytes());
        payload.put("dockerWslBytes", usage.dockerWslBytes());
        payload.put("totalBytes", usage.totalBytes());
        payload.put("growthRate", growthRate);
        payload.put("policyStats", policyStats);
        payload.put("latestJob", latestJobInfo);
        payload.put("storageRisk", evaluateStorageRisk(usage));
        payload.put("timestamp", System.currentTimeMillis());
        return payload;
    }

    public List<Map<String, Object>> getStorageUsageTrend(Integer days) {
        int safeDays = normalizeTrendDays(days);
        LocalDateTime start = DateTimeUtil.nowUtc().minusDays(safeDays);

        LambdaQueryWrapper<StorageUsageSnapshot> wrapper = new LambdaQueryWrapper<>();
        wrapper.ge(StorageUsageSnapshot::getTs, start)
                .orderByAsc(StorageUsageSnapshot::getTs)
                .last("LIMIT 3000");
        List<StorageUsageSnapshot> snapshots = storageUsageSnapshotMapper.selectList(wrapper);
        if (snapshots.isEmpty()) {
            UsageSnapshot usage = collectUsageSnapshot();
            StorageUsageSnapshot snapshot = saveSnapshot(usage, buildSnapshotMetadata("manual", "overview-seed"));
            snapshots = snapshot == null ? List.of() : List.of(snapshot);
        }

        List<Map<String, Object>> trend = new ArrayList<>();
        for (StorageUsageSnapshot item : snapshots) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ts", item.getTs());
            row.put("mysqlBytes", defaultLong(item.getMysqlBytes()));
            row.put("clickhouseBytes", defaultLong(item.getClickhouseBytes()));
            row.put("kafkaBytes", defaultLong(item.getKafkaBytes()));
            row.put("lakehouseBytes", defaultLong(item.getLakehouseBytes()));
            row.put("dockerWslBytes", defaultLong(item.getDockerWslBytes()));
            row.put("totalBytes", sumBytes(item));
            row.put("growthRate", item.getGrowthRate() == null ? BigDecimal.ZERO : item.getGrowthRate());
            trend.add(row);
        }
        return trend;
    }

    public StorageUsageSnapshot captureSnapshot(String triggerMode, String note) {
        UsageSnapshot usage = collectUsageSnapshot();
        return saveSnapshot(usage, buildSnapshotMetadata(triggerMode, note), DateTimeUtil.nowUtc());
    }

    public StorageUsageSnapshot captureSnapshotIfAbsent(String triggerMode, String note, LocalDateTime bucketTs) {
        LocalDateTime normalizedBucketTs = bucketTs == null ? DateTimeUtil.nowUtc().withNano(0) : bucketTs.withNano(0);
        StorageUsageSnapshot existing = findSnapshotAt(normalizedBucketTs);
        if (existing != null) {
            return existing;
        }
        UsageSnapshot usage = collectUsageSnapshot();
        return saveSnapshot(usage, buildSnapshotMetadata(triggerMode, note), normalizedBucketTs);
    }

    private String normalizeJobType(String jobType) {
        if (jobType == null || jobType.isBlank()) {
            return JOB_TYPE_RETENTION_CYCLE;
        }
        return jobType.trim().toUpperCase();
    }

    private String normalizeTriggerMode(String triggerMode) {
        if (triggerMode == null || triggerMode.isBlank()) {
            return "manual";
        }
        String normalized = triggerMode.trim().toLowerCase();
        if (!"auto".equals(normalized) && !"manual".equals(normalized)) {
            return "manual";
        }
        return normalized;
    }

    private LifecycleJobRun findTodayJob(String jobType) {
        LocalDateTime begin = DateTimeUtil.nowUtc().toLocalDate().atStartOfDay();
        LambdaQueryWrapper<LifecycleJobRun> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(LifecycleJobRun::getJobType, jobType)
                .ge(LifecycleJobRun::getStartAt, begin)
                .in(LifecycleJobRun::getStatus, JOB_STATUS_ACTIVE_OR_DONE)
                .orderByDesc(LifecycleJobRun::getStartAt)
                .last("LIMIT 1");
        return lifecycleJobRunMapper.selectOne(wrapper);
    }

    private List<DataRetentionPolicy> listEnabledPolicies() {
        LambdaQueryWrapper<DataRetentionPolicy> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(DataRetentionPolicy::getEnabled, 1)
                .orderByAsc(DataRetentionPolicy::getLayer);
        return dataRetentionPolicyMapper.selectList(wrapper);
    }

    private long applyPolicy(DataRetentionPolicy policy, boolean dryRun) {
        String layer = policy.getLayer().toUpperCase();
        int ttlDays = Math.max(1, policy.getTtlDays());

        if (layer.startsWith("MYSQL_")) {
            return cleanupMySqlLayer(layer, ttlDays, dryRun);
        }
        if (layer.startsWith("CLICKHOUSE_")) {
            return cleanupClickHouseLayer(layer, ttlDays, dryRun);
        }
        if (layer.startsWith("LAKEHOUSE_")) {
            return cleanupLakehouseLayer(layer, ttlDays, dryRun);
        }
        log.info("Skip unsupported policy layer: {}", layer);
        return 0L;
    }

    private long cleanupMySqlLayer(String layer, int ttlDays, boolean dryRun) {
        LayerTableMapping mapping = mysqlLayerMapping(layer);
        if (mapping == null) {
            return 0L;
        }
        validateIdentifier(mapping.table());
        validateIdentifier(mapping.timeColumn());
        LocalDateTime expireBefore = DateTimeUtil.nowUtc().minusDays(ttlDays);
        if (dryRun) {
            String countSql = "SELECT COUNT(*) FROM " + mapping.table() +
                    " WHERE " + mapping.timeColumn() + " < ?";
            Long count = mysqlJdbcTemplate.queryForObject(countSql, Long.class, expireBefore);
            return count == null ? 0L : count;
        }
        String deleteSql = "DELETE FROM " + mapping.table() +
                " WHERE " + mapping.timeColumn() + " < ?";
        return mysqlJdbcTemplate.update(deleteSql, expireBefore);
    }

    private long cleanupClickHouseLayer(String layer, int ttlDays, boolean dryRun) {
        LayerTableMapping mapping = clickHouseLayerMapping(layer);
        if (mapping == null) {
            return 0L;
        }
        validateIdentifier(mapping.table());
        validateIdentifier(mapping.timeColumn());
        LocalDateTime expireBefore = DateTimeUtil.nowUtc().minusDays(ttlDays);
        if (dryRun) {
            String countSql = "SELECT count() FROM " + mapping.table() +
                    " WHERE " + mapping.timeColumn() + " < ?";
            Long count = clickHouseJdbcTemplate.queryForObject(countSql, Long.class, expireBefore);
            return count == null ? 0L : count;
        }
        String deleteSql = "ALTER TABLE " + mapping.table() +
                " DELETE WHERE " + mapping.timeColumn() + " < ?";
        clickHouseJdbcTemplate.update(deleteSql, expireBefore);
        return 0L;
    }

    private void applyClickHouseTtl(DataRetentionPolicy policy) {
        LayerTableMapping mapping = clickHouseLayerMapping(policy.getLayer());
        if (mapping == null || policy.getTtlDays() == null || policy.getTtlDays() <= 0) {
            return;
        }
        validateIdentifier(mapping.table());
        validateIdentifier(mapping.timeColumn());
        String sql = "ALTER TABLE " + mapping.table() +
                " MODIFY TTL " + mapping.timeColumn() + " + INTERVAL " + policy.getTtlDays() + " DAY";
        clickHouseJdbcTemplate.execute(sql);
    }

    private long cleanupLakehouseLayer(String layer, int ttlDays, boolean dryRun) {
        String root = switch (layer) {
            case "LAKEHOUSE_ODS" -> properties.getLakehouseOdsPath();
            case "LAKEHOUSE_DWD" -> properties.getLakehouseDwdPath();
            case "LAKEHOUSE_PARQUET" -> properties.getLakehouseParquetPath();
            default -> null;
        };
        if (root == null || root.isBlank()) {
            return 0L;
        }
        Path path = Paths.get(root);
        if (!Files.exists(path)) {
            return 0L;
        }

        long reclaimed = 0L;
        LocalDateTime expireBefore = DateTimeUtil.nowUtc().minusDays(ttlDays);
        try (var stream = Files.walk(path)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                FileTime modifiedAt = Files.getLastModifiedTime(file);
                LocalDateTime modifiedTime = LocalDateTime.ofInstant(modifiedAt.toInstant(), DateTimeUtil.UTC_ZONE);
                if (modifiedTime.isAfter(expireBefore)) {
                    continue;
                }
                long size = Files.size(file);
                reclaimed += size;
                if (!dryRun) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("lakehouse cleanup failed: " + ex.getMessage(), ex);
        }
        return reclaimed;
    }

    private UsageSnapshot collectUsageSnapshot() {
        long mysqlBytes = queryMySqlBytes();
        long clickhouseBytes = queryClickHouseBytes();
        long kafkaBytes = queryKafkaBytes();
        long lakehouseBytes = queryLakehouseBytes();
        // 数据卷已用字节（跨平台主源）。沿用 dockerWslBytes 槽位以保持响应/快照表字段兼容。
        long dockerWslBytes = probeDataVolume().usedBytes();
        return new UsageSnapshot(mysqlBytes, clickhouseBytes, kafkaBytes, lakehouseBytes, dockerWslBytes);
    }

    private long queryMySqlBytes() {
        try {
            String sql = "SELECT COALESCE(SUM(data_length + index_length), 0) " +
                    "FROM information_schema.tables WHERE table_schema = DATABASE()";
            Long value = mysqlJdbcTemplate.queryForObject(sql, Long.class);
            return value == null ? 0L : value;
        } catch (Exception ex) {
            log.warn("Query MySQL bytes failed: {}", ex.getMessage());
            return 0L;
        }
    }

    private long queryClickHouseBytes() {
        try {
            List<Map<String, Object>> rows = storageStatsRepository.queryTableStorageStats(CLICKHOUSE_TRACKED_TABLES);
            long total = 0L;
            for (Map<String, Object> row : rows) {
                total += MonitoringUtils.toLong(row == null ? null : row.get("bytes_on_disk"));
            }
            return total;
        } catch (Exception ex) {
            log.warn("Query ClickHouse bytes failed: {}", ex.getMessage());
            return 0L;
        }
    }

    private long queryLakehouseBytes() {
        long total = 0L;
        total += folderSize(properties.getLakehouseOdsPath());
        total += folderSize(properties.getLakehouseDwdPath());
        total += folderSize(properties.getLakehouseParquetPath());
        return total;
    }

    private long folderSize(String folder) {
        if (folder == null || folder.isBlank()) {
            return 0L;
        }
        Path path = Paths.get(folder);
        if (!Files.exists(path)) {
            return 0L;
        }
        try (var stream = Files.walk(path)) {
            return stream.filter(Files::isRegularFile).mapToLong(file -> {
                try {
                    return Files.size(file);
                } catch (IOException ex) {
                    return 0L;
                }
            }).sum();
        } catch (IOException ex) {
            log.warn("Calculate folder size failed: path={}, err={}", folder, ex.getMessage());
            return 0L;
        }
    }

    private long queryKafkaBytes() {
        // 审计 override 开启时优先用审计文件中的 kafkaBytes；否则按配置的 Kafka 日志目录大小统计（为空则 0）。
        if (properties.isDockerAuditOverrideEnabled()) {
            long fromAudit = MonitoringUtils.toLong(readDockerAuditReport().values().get("kafkaBytes"));
            if (fromAudit > 0L) {
                return fromAudit;
            }
        }
        return folderSize(properties.getKafkaLogDir());
    }

    /**
     * 跨平台数据卷探测：默认查 JVM/容器根文件系统（{@code File.getTotalSpace/getUsableSpace}），
     * 任何 OS/容器均返回真实磁盘占用。若存在可读的 Docker 审计文件，则作为更精细的 override 叠加。
     */
    private VolumeStat probeDataVolume() {
        // 1) 可选增强：Docker-WSL 审计 override（默认关闭，避免陈旧审计文件覆盖真实卷探测）
        DockerAuditReport report = properties.isDockerAuditOverrideEnabled()
                ? readDockerAuditReport()
                : new DockerAuditReport(Map.of(), false, "DISABLED", "audit-override-disabled");
        if (report.available()) {
            long total = MonitoringUtils.toLong(report.values().get("dockerWslTotalBytes"));
            long used = MonitoringUtils.toLong(report.values().get("dockerWslUsedBytes"));
            if (used <= 0L) {
                used = MonitoringUtils.toLong(report.values().get("dockerWslBytes"));
            }
            double rate = MonitoringUtils.toDouble(report.values().get("dockerWslUsageRate"));
            if (rate <= 0.0 && total > 0L && used > 0L) {
                rate = (double) used / (double) total;
            }
            if (total > 0L || used > 0L || rate > 0.0) {
                return new VolumeStat(total, used, rate, true, "audit-report");
            }
        }
        // 2) 默认主源：JVM 原生文件系统探测（跨平台、恒可用）
        String path = properties.getDataVolumePath();
        if (path == null || path.isBlank()) {
            path = "/";
        }
        java.io.File volume = new java.io.File(path);
        if (!volume.exists()) {
            return new VolumeStat(0L, 0L, 0.0, false, "data-volume-path-missing");
        }
        long total = volume.getTotalSpace();
        if (total <= 0L) {
            return new VolumeStat(0L, 0L, 0.0, false, "data-volume-unreadable");
        }
        long usable = volume.getUsableSpace();
        long used = Math.max(0L, total - usable);
        double rate = (double) used / (double) total;
        return new VolumeStat(total, used, rate, true, "filesystem");
    }

    private Map<String, Object> evaluateStorageRisk(UsageSnapshot usage) {
        Map<String, Object> risk = new LinkedHashMap<>();
        risk.put("enabled", properties.isRiskAlertEnabled());

        VolumeStat volume = probeDataVolume();
        long usedBytes = volume.usedBytes();
        long totalBytes = volume.totalBytes();
        double usageRate = Math.max(0.0, Math.min(volume.usageRate(), 1.0));

        double warnRate = Math.max(0.0, properties.getDockerWslWarnRate());
        double criticalRate = Math.max(warnRate, properties.getDockerWslCriticalRate());
        long warnBytes = Math.max(0L, properties.getDockerWslWarnBytes());
        long criticalBytes = Math.max(warnBytes, properties.getDockerWslCriticalBytes());

        // 卷不可探测（路径缺失/不可读）才 UNKNOWN —— 不再因"缺审计文件"而环境性常驻 UNKNOWN。
        boolean unknown = properties.isRiskAlertEnabled() && !volume.available();
        boolean critical = properties.isRiskAlertEnabled()
                && !unknown
                && ((criticalRate > 0.0 && usageRate >= criticalRate)
                        || (criticalBytes > 0 && usedBytes >= criticalBytes));
        boolean warning = properties.isRiskAlertEnabled()
                && !unknown
                && !critical
                && ((warnRate > 0.0 && usageRate >= warnRate)
                        || (warnBytes > 0 && usedBytes >= warnBytes));

        String level = unknown ? "UNKNOWN" : (critical ? "CRITICAL" : (warning ? "WARN" : "HEALTHY"));
        String reason = unknown ? volume.source()
                : critical ? "data-volume-over-critical-threshold"
                : (warning ? "data-volume-over-warn-threshold" : "within-threshold");

        BigDecimal usageRateScaled = BigDecimal.valueOf(usageRate).setScale(4, RoundingMode.HALF_UP);
        risk.put("level", level);
        risk.put("reason", reason);
        risk.put("auditReportStatus", volume.available() ? "READY" : "UNAVAILABLE");
        risk.put("volumeSource", volume.source());
        // 兼容字段：沿用 dockerWsl* 键名供既有前端读取（语义已为「数据卷」）。
        risk.put("dockerWslUsedBytes", usedBytes);
        risk.put("dockerWslTotalBytes", totalBytes);
        risk.put("dockerWslUsageRate", usageRateScaled);
        // 语义更清晰的同义字段，供前端逐步迁移。
        risk.put("volumeUsedBytes", usedBytes);
        risk.put("volumeTotalBytes", totalBytes);
        risk.put("volumeUsageRate", usageRateScaled);
        risk.put("warnRate", BigDecimal.valueOf(warnRate).setScale(4, RoundingMode.HALF_UP));
        risk.put("criticalRate", BigDecimal.valueOf(criticalRate).setScale(4, RoundingMode.HALF_UP));
        risk.put("warnBytes", warnBytes);
        risk.put("criticalBytes", criticalBytes);
        return risk;
    }

    private DockerAuditReport readDockerAuditReport() {
        String reportPath = properties.getDockerAuditReportPath();
        if (reportPath == null || reportPath.isBlank()) {
            return new DockerAuditReport(Map.of(), false, "MISSING_PATH", "docker-audit-path-missing");
        }
        Path path = Paths.get(reportPath);
        if (!Files.exists(path)) {
            return new DockerAuditReport(Map.of(), false, "MISSING_FILE", "docker-audit-report-missing");
        }
        // [C2] \u4E0D\u53EF\u8BFB\u6743\u9650\u662F rootless \u5BB9\u5668\u7684\u9884\u671F\u73AF\u5883\u9650\u5236\uFF08\u5377\u6587\u4EF6 uid \u4E0D\u5339\u914D\uFF09\uFF0C
        // \u4E0D\u5E94\u6BCF\u5468\u671F\u5237 WARN\uFF1B\u964D DEBUG\uFF0C\u5E76\u7528\u660E\u786E\u72B6\u6001\u7801\u533A\u5206\u300C\u5BA1\u8BA1\u672A\u542F\u7528\u300D\u4E0E\u300C\u771F\u5B9E\u635F\u574F\u300D\u3002
        if (!Files.isReadable(path)) {
            log.debug("Docker audit report not readable (rootless env expected): {}", reportPath);
            return new DockerAuditReport(Map.of(), false, "NOT_READABLE", "docker-audit-not-readable");
        }
        try {
            String content = Files.readString(path);
            if (content == null || content.isBlank()) {
                return new DockerAuditReport(Map.of(), false, "EMPTY_FILE", "docker-audit-report-empty");
            }
            if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
                content = content.substring(1);
            }
            Map<String, Object> parsed = MAPPER.readValue(content,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
            return new DockerAuditReport(parsed == null ? Map.of() : parsed, true, "READY", "ready");
        } catch (java.nio.file.AccessDeniedException | java.nio.file.NoSuchFileException ex) {
            // \u6743\u9650/\u6587\u4EF6\u6D88\u5931\uFF1A\u73AF\u5883\u6027\u95EE\u9898\uFF0CDEBUG \u5373\u53EF
            log.debug("Docker audit report access issue: {}", ex.getMessage());
            return new DockerAuditReport(Map.of(), false, "NOT_READABLE", "docker-audit-not-readable");
        } catch (Exception ex) {
            // \u4EC5\u771F\u6B63\u7684\u5185\u5BB9\u635F\u574F / \u89E3\u6790\u5931\u8D25\u624D WARN\uFF08\u8FD9\u624D\u9700\u8981\u4EBA\u4ECB\u5165\uFF09
            log.warn("Docker audit report parse failed: {}", ex.getMessage());
            return new DockerAuditReport(Map.of(), false, "UNREADABLE", "docker-audit-report-unreadable");
        }
    }

    private StorageUsageSnapshot saveSnapshot(UsageSnapshot usage, String metadata) {
        return saveSnapshot(usage, metadata, DateTimeUtil.nowUtc());
    }

    private StorageUsageSnapshot saveSnapshot(UsageSnapshot usage, String metadata, LocalDateTime ts) {
        if (usage == null) {
            return null;
        }
        StorageUsageSnapshot latest = latestSnapshot();
        long previousTotal = latest == null ? 0L : sumBytes(latest);
        BigDecimal growthRate = calculateGrowthRate(previousTotal, usage.totalBytes());
        LocalDateTime snapshotTs = ts == null ? DateTimeUtil.nowUtc() : ts.withNano(0);

        StorageUsageSnapshot snapshot = StorageUsageSnapshot.builder()
                .ts(snapshotTs)
                .mysqlBytes(usage.mysqlBytes())
                .clickhouseBytes(usage.clickhouseBytes())
                .kafkaBytes(usage.kafkaBytes())
                .lakehouseBytes(usage.lakehouseBytes())
                .dockerWslBytes(usage.dockerWslBytes())
                .growthRate(growthRate)
                .metadata(metadata)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        storageUsageSnapshotMapper.insert(snapshot);
        return snapshot;
    }

    private StorageUsageSnapshot findSnapshotAt(LocalDateTime ts) {
        if (ts == null) {
            return null;
        }
        LambdaQueryWrapper<StorageUsageSnapshot> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StorageUsageSnapshot::getTs, ts)
                .orderByDesc(StorageUsageSnapshot::getCreatedAt)
                .last("LIMIT 1");
        return storageUsageSnapshotMapper.selectOne(wrapper);
    }

    private StorageUsageSnapshot latestSnapshot() {
        LambdaQueryWrapper<StorageUsageSnapshot> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByDesc(StorageUsageSnapshot::getTs).last("LIMIT 1");
        return storageUsageSnapshotMapper.selectOne(wrapper);
    }

    private LifecycleJobRun latestJob() {
        LambdaQueryWrapper<LifecycleJobRun> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByDesc(LifecycleJobRun::getStartAt).last("LIMIT 1");
        return lifecycleJobRunMapper.selectOne(wrapper);
    }

    private int normalizeTrendDays(Integer days) {
        int defaultDays = Math.max(1, properties.getTrendDaysDefault());
        int safe = days == null ? defaultDays : days;
        if (safe < 1) {
            return 1;
        }
        return Math.min(safe, 180);
    }

    private String buildSnapshotMetadata(String triggerMode, String note) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("triggerMode", triggerMode == null ? "manual" : triggerMode);
        metadata.put("note", note == null ? "" : note);
        metadata.put("createdAt", DateTimeUtil.formatUtcInstant(DateTimeUtil.nowUtc()));
        try {
            return MAPPER.writeValueAsString(metadata);
        } catch (Exception ex) {
            log.warn("Failed to serialize snapshot metadata: {}", ex.getMessage());
            return "{}";
        }
    }

    private BigDecimal calculateGrowthRate(long previousTotal, long currentTotal) {
        if (previousTotal <= 0L) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(currentTotal - previousTotal)
                .divide(BigDecimal.valueOf(previousTotal), 6, RoundingMode.HALF_UP);
    }

    private long sumBytes(StorageUsageSnapshot snapshot) {
        return defaultLong(snapshot.getMysqlBytes())
                + defaultLong(snapshot.getClickhouseBytes())
                + defaultLong(snapshot.getKafkaBytes())
                + defaultLong(snapshot.getLakehouseBytes())
                + defaultLong(snapshot.getDockerWslBytes());
    }

    private long defaultLong(Long value) {
        return value == null ? 0L : value;
    }

    private String generateJobId() {
        return "LCJ-" + DateTimeUtil.nowUtc().format(JOB_ID_TIME_FORMATTER) + "-"
                + UUID.randomUUID().toString().substring(0, 8);
    }

    private LayerTableMapping mysqlLayerMapping(String layer) {
        return switch (layer) {
            case "MYSQL_ALERT_RECORDS" -> new LayerTableMapping("alert_records", "created_at");
            case "MYSQL_API_AUDIT_LOGS" -> new LayerTableMapping("api_audit_logs", "created_at");
            case "MYSQL_BACKTEST_RUNS" -> new LayerTableMapping("backtest_runs", "created_at");
            default -> null;
        };
    }

    private LayerTableMapping clickHouseLayerMapping(String layer) {
        return switch (layer) {
            case "CLICKHOUSE_TRADE_DETAILS" -> new LayerTableMapping("trade_details", "event_time");
            case "CLICKHOUSE_KLINE_DATA" -> new LayerTableMapping("kline_data", "open_time");
            case "CLICKHOUSE_ODS_TRADE_RAW" -> new LayerTableMapping("ods_trade_raw", "event_time");
            case "CLICKHOUSE_DWD_TRADE_NORM" -> new LayerTableMapping("dwd_trade_norm", "event_time");
            case "CLICKHOUSE_DWS_FUSED_TICKER_1S" -> new LayerTableMapping("dws_fused_ticker_1s", "ts");
            case "CLICKHOUSE_DWS_KLINE_1M" -> new LayerTableMapping("dws_kline_1m", "open_time");
            case "CLICKHOUSE_ADS_FEATURE_SNAPSHOT_1M" -> new LayerTableMapping("ads_feature_snapshot_1m", "ts");
            case "CLICKHOUSE_ADS_MODEL_SIGNAL_1M" -> new LayerTableMapping("ads_model_signal_1m", "ts");
            case "CLICKHOUSE_ADS_MODEL_SIGNAL_ACTIVE_1M" -> new LayerTableMapping("ads_model_signal_active_1m", "ts");
            case "CLICKHOUSE_ADS_MODEL_DRIFT_1H" -> new LayerTableMapping("ads_model_drift_1h", "ts");
            case "CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M" -> new LayerTableMapping("ads_signal_outcome_eval_1m", "signal_ts");
            case "CLICKHOUSE_ADS_DQ_EVENT_QUARANTINE" -> new LayerTableMapping("ads_dq_event_quarantine", "quarantined_at");
            case "CLICKHOUSE_ADS_DQ_METRICS_1M" -> new LayerTableMapping("ads_dq_metrics_1m", "ts");
            case "CLICKHOUSE_ADS_SOURCE_HEALTH_1M" -> new LayerTableMapping("ads_source_health_1m", "ts");
            default -> null;
        };
    }

    private record LayerTableMapping(String table, String timeColumn) {
    }

    private record DockerAuditReport(
            Map<String, Object> values,
            boolean available,
            String status,
            String reason) {
    }

    /**
     * 数据卷探测结果。{@code source} 取值：{@code filesystem}（JVM 原生探测）、
     * {@code audit-report}（Docker 审计 override）、或不可用原因（{@code data-volume-path-missing} 等）。
     */
    private record VolumeStat(
            long totalBytes,
            long usedBytes,
            double usageRate,
            boolean available,
            String source) {
    }

    /** 防御性校验：确保动态拼接的SQL标识符仅包含安全字符（字母、数字、下划线） */
    private static void validateIdentifier(String identifier) {
        if (identifier == null || !identifier.matches("^[a-zA-Z_][a-zA-Z0-9_]*$")) {
            throw new IllegalArgumentException("Unsafe SQL identifier: " + identifier);
        }
    }

    private record UsageSnapshot(long mysqlBytes, long clickhouseBytes, long kafkaBytes, long lakehouseBytes,
            long dockerWslBytes) {
        long totalBytes() {
            return mysqlBytes + clickhouseBytes + kafkaBytes + lakehouseBytes + dockerWslBytes;
        }
    }
}
