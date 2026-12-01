package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.DataRetentionPolicy;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.entity.StorageUsageSnapshot;
import com.crypto.api.repository.DataRetentionPolicyMapper;
import com.crypto.api.repository.LifecycleJobRunMapper;
import com.crypto.api.repository.StorageUsageSnapshotMapper;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.constants.MarketDataTables;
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
import com.crypto.api.exception.BusinessException;
import com.fasterxml.jackson.core.type.TypeReference;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.util.stream.Stream;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 存储治理服务
 */
@Slf4j
@Service
public class StorageGovernanceService {

    private static final DateTimeFormatter JOB_ID_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private static final String JOB_STATUS_RUNNING = LifecycleJobRun.STATUS_RUNNING;
    private static final String JOB_STATUS_SUCCESS = LifecycleJobRun.STATUS_SUCCESS;
    private static final String JOB_STATUS_FAILED = LifecycleJobRun.STATUS_FAILED;
    private static final String JOB_TYPE_RETENTION_CYCLE = "RETENTION_CYCLE";
    private static final Set<String> JOB_STATUS_ACTIVE_OR_DONE = Set.of(JOB_STATUS_RUNNING, JOB_STATUS_SUCCESS);

    private final DataRetentionPolicyMapper dataRetentionPolicyMapper;
    private final LifecycleJobRunMapper lifecycleJobRunMapper;
    private final StorageUsageSnapshotMapper storageUsageSnapshotMapper;
    private final JdbcTemplate mysqlJdbcTemplate;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final StorageGovernanceProperties properties;
    private final StorageLifecycleJobStore jobStore;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public StorageGovernanceService(DataRetentionPolicyMapper dataRetentionPolicyMapper,
            LifecycleJobRunMapper lifecycleJobRunMapper,
            StorageUsageSnapshotMapper storageUsageSnapshotMapper,
            @Qualifier("mysqlJdbcTemplate") JdbcTemplate mysqlJdbcTemplate,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            StorageGovernanceProperties properties, StorageLifecycleJobStore jobStore) {
        this.dataRetentionPolicyMapper = dataRetentionPolicyMapper;
        this.lifecycleJobRunMapper = lifecycleJobRunMapper;
        this.storageUsageSnapshotMapper = storageUsageSnapshotMapper;
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.properties = properties;
        this.jobStore = jobStore;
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
        if (ttlDays != null && (ttlDays < 1 || ttlDays > 3650)) {
            throw BusinessException.badRequest("保留天数必须在 1 至 3650 之间");
        }
        if (ttlDays != null) {
            policy.setTtlDays(ttlDays);
        }
        if (compressCodec != null || archiveEnabled != null || activeWindow != null) {
            throw BusinessException.badRequest("压缩、归档和执行时段由部署配置管理，此接口仅修改保留天数与任务启停");
        }
        if (enabled != null) {
            policy.setEnabled(Boolean.TRUE.equals(enabled) ? 1 : 0);
        }
        policy.setUpdatedBy(updatedBy == null ? 0L : updatedBy);
        policy.setUpdatedAt(DateTimeUtil.nowUtc());
        dataRetentionPolicyMapper.updateById(policy);

        // 保留策略只控制治理任务；表级 TTL 独立由 schema 维护，避免跨数据库部分提交。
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

    public LifecycleJobRun triggerLifecycleJob(String jobType,
            String triggerMode,
            Long createdBy,
            boolean force,
            boolean dryRun) {
        requireDetachedExecution();
        String normalizedJobType = dryRun ? "RETENTION_PREVIEW" : normalizeJobType(jobType);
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
        return executeLifecycle(jobStore.create(run));
    }

    public LifecycleJobRun recoverExpiredLifecycleJob() {
        requireDetachedExecution();
        StorageLifecycleJobStore.Claim claim = jobStore.claimExpired();
        if (claim != null) {
            log.warn("生命周期任务租约过期，自动重新执行: jobId={}, attempt={}",
                    claim.run().getJobId(), claim.run().getAttemptCount());
        }
        return claim == null ? null : executeLifecycle(claim);
    }

    private LifecycleJobRun executeLifecycle(StorageLifecycleJobStore.Claim claim) {
        LifecycleJobRun run = claim.run();
        boolean dryRun = "RETENTION_PREVIEW".equals(run.getJobType());
        List<String> errors = new ArrayList<>();
        long reclaimedBytesByDeletion = 0L;
        StorageUsageSnapshot snapshot = null;
        try {
            UsageSnapshot before = collectUsageSnapshot();
            run.setBytesBefore(before.totalBytes());
            jobStore.heartbeat(claim);
            List<DataRetentionPolicy> enabledPolicies = listEnabledPolicies();
            for (DataRetentionPolicy policy : enabledPolicies) {
                if (policy == null || policy.getLayer() == null || policy.getTtlDays() == null) {
                    continue;
                }
                jobStore.heartbeat(claim);
                try {
                    reclaimedBytesByDeletion += applyPolicy(policy, dryRun);
                } catch (Exception ex) {
                    log.warn("Retention policy failed: layer={}", policy.getLayer(), ex);
                    errors.add(policy.getLayer() + ": " + ex.getClass().getSimpleName());
                }
            }

            UsageSnapshot after = collectUsageSnapshot();
            jobStore.heartbeat(claim);
            run.setBytesAfter(after.totalBytes());
            // 数据库返回的行数不是字节，后台合并/新写入也不能归因于本次清理。
            run.setReclaimedBytes(dryRun ? 0L : reclaimedBytesByDeletion);
            run.setEndAt(DateTimeUtil.nowUtc());
            run.setStatus(errors.isEmpty() ? JOB_STATUS_SUCCESS : JOB_STATUS_FAILED);
            run.setErrorSummary(errors.isEmpty() ? null : boundedErrorSummary(String.join("; ", errors)));
            run.setUpdatedAt(DateTimeUtil.nowUtc());
            if (properties.isSnapshotEnabled()) {
                snapshot = buildSnapshot(after, buildSnapshotMetadata(run.getTriggerMode(), run.getJobId()), DateTimeUtil.nowUtc());
            }
        } catch (StorageLifecycleJobStore.OwnershipLostException lost) {
            return currentLifecycleRun(run.getJobId());
        } catch (Exception ex) {
            run.setStatus(JOB_STATUS_FAILED);
            run.setEndAt(DateTimeUtil.nowUtc());
            run.setErrorSummary(ex.getClass().getSimpleName());
            run.setUpdatedAt(DateTimeUtil.nowUtc());
            log.error("生命周期任务执行失败，已提交的跨系统清理不会回滚: jobId={}", run.getJobId(), ex);
        }
        // 审计意图在外部操作前已独立提交；最终记录失败不能被包装为执行成功。
        try {
            jobStore.complete(claim, snapshot);
        } catch (StorageLifecycleJobStore.OwnershipLostException lost) {
            return currentLifecycleRun(run.getJobId());
        }
        return run;
    }

    private LifecycleJobRun currentLifecycleRun(String jobId) {
        log.warn("生命周期执行身份已失效，返回当前任务状态: jobId={}", jobId);
        LifecycleJobRun current = getJob(jobId);
        if (current == null) throw new IllegalStateException("生命周期任务记录不存在: " + jobId);
        return current;
    }

    private static void requireDetachedExecution() {
        // 同步作用域即使没有实际事务，也可能让 MyBatis 将连接保留到整个清理结束。
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("生命周期清理不能在事务或事务同步作用域中执行");
        }
    }

    public Map<String, Object> getStorageOverview() {
        UsageSnapshot usage = collectUsageSnapshot();
        StorageUsageSnapshot latest = latestSnapshot();
        long previousTotal = latest == null ? 0L : sumBytes(latest);
        BigDecimal growthRate = usage.complete() && latest != null && latest.getMysqlBytes() != null
                && latest.getClickhouseBytes() != null && latest.getKafkaBytes() != null && latest.getLakehouseBytes() != null
                ? calculateGrowthRate(previousTotal, usage.totalBytes()) : null;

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
            latestJobInfo.put("bytesBefore", latestJob.getBytesBefore());
            latestJobInfo.put("bytesAfter", latestJob.getBytesAfter());
            latestJobInfo.put("reclaimedBytes", latestJob.getReclaimedBytes());
            latestJobInfo.put("errorSummary", latestJob.getErrorSummary());
            latestJobInfo.put("attemptCount", latestJob.getAttemptCount());
            latestJobInfo.put("updatedAt", latestJob.getUpdatedAt());
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mysqlBytes", usage.mysqlBytes());
        payload.put("clickhouseBytes", usage.clickhouseBytes());
        payload.put("kafkaBytes", usage.kafkaBytes());
        payload.put("lakehouseBytes", usage.lakehouseBytes());
        payload.put("dockerWslBytes", usage.dockerWslBytes());
        payload.put("totalBytes", usage.totalBytes());
        payload.put("totalComplete", usage.complete());
        payload.put("measurementScope", "MySQL 当前库表估算 + ClickHouse 当前库 active parts + 可读 Kafka/Lakehouse 目录；整盘占用单列，不参与相加");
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
                .orderByDesc(StorageUsageSnapshot::getTs)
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
            row.put("mysqlBytes", item.getMysqlBytes());
            row.put("clickhouseBytes", item.getClickhouseBytes());
            row.put("kafkaBytes", item.getKafkaBytes());
            row.put("lakehouseBytes", item.getLakehouseBytes());
            row.put("dockerWslBytes", item.getDockerWslBytes());
            row.put("totalBytes", sumBytes(item));
            row.put("growthRate", item.getGrowthRate());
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

    private static String boundedErrorSummary(String summary) {
        // 表字段为 VARCHAR(1000)。完整异常留在服务日志，UI 只暴露策略名与异常类型。
        return summary.length() <= 1000 ? summary : summary.substring(0, 997) + "...";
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
        throw new IllegalStateException("No cleanup target for retention layer " + layer);
    }

    private long cleanupMySqlLayer(String layer, int ttlDays, boolean dryRun) {
        LayerTableMapping mapping = mysqlLayerMapping(layer);
        validateIdentifier(mapping.table());
        validateIdentifier(mapping.timeColumn());
        LocalDateTime expireBefore = DateTimeUtil.nowUtc().minusDays(ttlDays);
        if (dryRun) {
            String countSql = "SELECT COUNT(*) FROM " + mapping.table() +
                    " WHERE " + mapping.timeColumn() + " < ?";
            mysqlJdbcTemplate.queryForObject(countSql, Long.class, expireBefore);
            return 0L;
        }
        String deleteSql = "DELETE FROM " + mapping.table() +
                " WHERE " + mapping.timeColumn() + " < ?";
        mysqlJdbcTemplate.update(deleteSql, expireBefore);
        return 0L;
    }

    private long cleanupClickHouseLayer(String layer, int ttlDays, boolean dryRun) {
        String expireBefore = DateTimeUtil.nowUtc().minusDays(ttlDays)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        for (LayerTableMapping mapping : clickHouseLayerMappings(layer)) {
            validateIdentifier(mapping.table());
            validateIdentifier(mapping.timeColumn());
            if (dryRun) {
                String countSql = "SELECT count() FROM " + mapping.table() +
                        " WHERE " + mapping.timeColumn() + " < ?";
                clickHouseJdbcTemplate.queryForObject(countSql, Long.class, expireBefore);
            } else {
                String deleteSql = "ALTER TABLE " + mapping.table() +
                        " DELETE WHERE " + mapping.timeColumn() + " < ? SETTINGS mutations_sync = 1";
                clickHouseJdbcTemplate.update(deleteSql, expireBefore);
            }
        }
        return 0L;
    }

    private long cleanupLakehouseLayer(String layer, int ttlDays, boolean dryRun) {
        String root = switch (layer) {
            case "LAKEHOUSE_ODS" -> properties.getLakehouseOdsPath();
            case "LAKEHOUSE_DWD" -> properties.getLakehouseDwdPath();
            case "LAKEHOUSE_PARQUET" -> properties.getLakehouseParquetPath();
            default -> throw new IllegalStateException("No cleanup target for retention layer " + layer);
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
                try {
                    FileTime modifiedAt = Files.getLastModifiedTime(file);
                    LocalDateTime modifiedTime = LocalDateTime.ofInstant(modifiedAt.toInstant(), DateTimeUtil.UTC_ZONE);
                    if (modifiedTime.isAfter(expireBefore)) {
                        continue;
                    }
                    long size = Files.size(file);
                    if (!dryRun && Files.deleteIfExists(file)) {
                        reclaimed += size;
                    }
                } catch (NoSuchFileException removed) {
                    // 重跑或并行清理已删除的文件无需再次计入回收量。
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("lakehouse cleanup failed: " + ex.getMessage(), ex);
        }
        return reclaimed;
    }

    private UsageSnapshot collectUsageSnapshot() {
        Long mysqlBytes = queryMySqlBytes();
        Long clickhouseBytes = queryClickHouseBytes();
        Long kafkaBytes = queryKafkaBytes();
        Long lakehouseBytes = queryLakehouseBytes();
        // 数据卷已用字节（跨平台主源）。沿用 dockerWslBytes 槽位以保持响应/快照表字段兼容。
        VolumeStat volume = probeDataVolume();
        Long dockerWslBytes = volume.available() ? volume.usedBytes() : null;
        return new UsageSnapshot(mysqlBytes, clickhouseBytes, kafkaBytes, lakehouseBytes, dockerWslBytes);
    }

    private Long queryMySqlBytes() {
        try {
            String sql = "SELECT COALESCE(SUM(data_length + index_length), 0) " +
                    "FROM information_schema.tables WHERE table_schema = DATABASE()";
            Long value = mysqlJdbcTemplate.queryForObject(sql, Long.class);
            return value == null ? 0L : value;
        } catch (Exception ex) {
            log.warn("Query MySQL bytes failed: {}", ex.getMessage());
            return null;
        }
    }

    private Long queryClickHouseBytes() {
        try {
            return clickHouseJdbcTemplate.queryForObject(
                    "SELECT coalesce(sum(bytes_on_disk), 0) FROM system.parts WHERE active AND database = currentDatabase()",
                    Long.class);
        } catch (Exception ex) {
            log.warn("Query ClickHouse bytes failed: {}", ex.getMessage());
            return null;
        }
    }

    private Long queryLakehouseBytes() {
        Long ods = folderSize(properties.getLakehouseOdsPath());
        Long dwd = folderSize(properties.getLakehouseDwdPath());
        Long parquet = folderSize(properties.getLakehouseParquetPath());
        return ods == null || dwd == null || parquet == null ? null : ods + dwd + parquet;
    }

    private Long folderSize(String folder) {
        if (folder == null || folder.isBlank()) return null;
        Path path = Paths.get(folder);
        if (!Files.isDirectory(path)) return null;
        try (var stream = Files.walk(path)) {
            long bytes = 0;
            var iterator = stream.filter(Files::isRegularFile).iterator();
            while (iterator.hasNext()) bytes += Files.size(iterator.next());
            return bytes;
        } catch (IOException | java.io.UncheckedIOException ex) {
            log.warn("Calculate folder size failed: path={}, err={}", folder, ex.getMessage());
            return null;
        }
    }

    private Long queryKafkaBytes() {
        // 审计 override 开启时优先用审计文件中的 kafkaBytes；否则按配置的 Kafka 日志目录大小统计（为空则 0）。
        if (properties.isDockerAuditOverrideEnabled()) {
            long fromAudit = MonitoringUtils.toLong(readDockerAuditReport().values().get("kafkaBytes"));
            if (fromAudit > 0L) {
                return fromAudit;
            }
        }
        String logDir = properties.getKafkaLogDir();
        return logDir == null || logDir.isBlank() || !Files.isDirectory(Paths.get(logDir))
                ? null : folderSize(logDir);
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
        // \u4E0D\u53EF\u8BFB\u6743\u9650\u662F rootless \u5BB9\u5668\u7684\u9884\u671F\u73AF\u5883\u9650\u5236\uFF08\u5377\u6587\u4EF6 uid \u4E0D\u5339\u914D\uFF09\uFF0C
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
                    new TypeReference<Map<String, Object>>() {});
            return new DockerAuditReport(parsed == null ? Map.of() : parsed, true, "READY", "ready");
        } catch (AccessDeniedException | NoSuchFileException ex) {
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
        StorageUsageSnapshot snapshot = buildSnapshot(usage, metadata, ts);
        if (snapshot != null) storageUsageSnapshotMapper.insert(snapshot);
        return snapshot;
    }

    private StorageUsageSnapshot buildSnapshot(UsageSnapshot usage, String metadata, LocalDateTime ts) {
        if (usage == null) {
            return null;
        }
        StorageUsageSnapshot latest = latestSnapshot();
        long previousTotal = latest == null ? 0L : sumBytes(latest);
        BigDecimal growthRate = usage.complete() && latest != null && latest.getMysqlBytes() != null
                && latest.getClickhouseBytes() != null && latest.getKafkaBytes() != null && latest.getLakehouseBytes() != null
                ? calculateGrowthRate(previousTotal, usage.totalBytes()) : null;
        LocalDateTime snapshotTs = ts == null ? DateTimeUtil.nowUtc() : ts.withNano(0);

        return StorageUsageSnapshot.builder()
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
                + defaultLong(snapshot.getLakehouseBytes());
    }

    private long defaultLong(Long value) {
        return value == null ? 0L : value;
    }

    private String generateJobId() {
        return "LCJ-" + DateTimeUtil.nowUtc().format(JOB_ID_TIME_FORMATTER) + "-"
                + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 策略层 → 表与时间列；与 data_retention_policies 的种子一一对应（该约束，由 StorageGovernanceServiceTest 守护）。 */
    private static final Map<String, LayerTableMapping> MYSQL_LAYERS = Map.of(
            "MYSQL_ALERT_RECORDS", new LayerTableMapping("alert_records", "created_at"),
            "MYSQL_API_AUDIT_LOGS", new LayerTableMapping("api_audit_logs", "created_at"),
            "MYSQL_BACKTEST_RUNS", new LayerTableMapping("backtest_runs", "created_at"));

    private static final Map<String, LayerTableMapping> CLICKHOUSE_LAYERS = Map.ofEntries(
            Map.entry("CLICKHOUSE_TRADE_DETAILS", new LayerTableMapping("trade_details", "event_time")),
            Map.entry("CLICKHOUSE_KLINE_DATA", new LayerTableMapping("kline_data", "open_time")),
            Map.entry("CLICKHOUSE_MARKET_STATS", new LayerTableMapping("market_stats", "stat_time")),
            Map.entry("CLICKHOUSE_ODS_TRADE_RAW", new LayerTableMapping("ods_trade_raw", "event_time")),
            Map.entry("CLICKHOUSE_DWD_TRADE_NORM", new LayerTableMapping("dwd_trade_norm", "event_time")),
            Map.entry("CLICKHOUSE_DWS_FUSED_TICKER_1S", new LayerTableMapping("dws_fused_ticker_1s", "ts")),
            Map.entry("CLICKHOUSE_DWS_KLINE_1M", new LayerTableMapping("dws_kline_1m", "open_time")),
            Map.entry("CLICKHOUSE_DWS_KLINE_5M", new LayerTableMapping("dws_kline_5m", "open_time")),
            Map.entry("CLICKHOUSE_DWS_KLINE_15M", new LayerTableMapping("dws_kline_15m", "open_time")),
            Map.entry("CLICKHOUSE_DWS_KLINE_1H", new LayerTableMapping("dws_kline_1h", "open_time")),
            Map.entry("CLICKHOUSE_ADS_FEATURE_SNAPSHOT_1M", new LayerTableMapping("ads_feature_snapshot_1m", "ts")),
            Map.entry("CLICKHOUSE_ADS_MODEL_SIGNAL_1M", new LayerTableMapping("ads_model_signal_1m", "ts")),
            Map.entry("CLICKHOUSE_ADS_MODEL_SIGNAL_ACTIVE_1M", new LayerTableMapping("ads_model_signal_active_1m", "ts")),
            Map.entry("CLICKHOUSE_ADS_MODEL_DRIFT_1H", new LayerTableMapping("ads_model_drift_1h", "ts")),
            Map.entry("CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M",
                    new LayerTableMapping("ads_signal_outcome_eval_1m", "signal_ts")),
            Map.entry("CLICKHOUSE_ADS_DQ_EVENT_QUARANTINE",
                    new LayerTableMapping("ads_dq_event_quarantine", "quarantined_at")),
            Map.entry("CLICKHOUSE_ADS_DQ_METRICS_1M", new LayerTableMapping("ads_dq_metrics_1m", "ts")),
            Map.entry("CLICKHOUSE_ADS_SOURCE_HEALTH_1M", new LayerTableMapping("ads_source_health_1m", "ts")),
            Map.entry("CLICKHOUSE_ADS_ARBITRAGE_ALERTS", new LayerTableMapping("ads_arbitrage_alerts", "detected_at")));

    private static final java.util.Set<String> LAKEHOUSE_LAYERS =
            java.util.Set.of("LAKEHOUSE_ODS", "LAKEHOUSE_DWD", "LAKEHOUSE_PARQUET");

    /** 全部有清理目标的层。 */
    static java.util.Set<String> mappedLayers() {
        java.util.Set<String> layers = new java.util.TreeSet<>(MYSQL_LAYERS.keySet());
        layers.addAll(CLICKHOUSE_LAYERS.keySet());
        layers.addAll(LAKEHOUSE_LAYERS);
        return layers;
    }

    /** 启用了却没有清理目标的层是配置错误：任务记失败，不再静默跳过。 */
    private static LayerTableMapping requireMapping(Map<String, LayerTableMapping> layers, String layer) {
        LayerTableMapping mapping = layers.get(layer);
        if (mapping == null) {
            throw new IllegalStateException("No cleanup target for retention layer " + layer);
        }
        return mapping;
    }

    private LayerTableMapping mysqlLayerMapping(String layer) {
        return requireMapping(MYSQL_LAYERS, layer);
    }

    private List<LayerTableMapping> clickHouseLayerMappings(String layer) {
        LayerTableMapping facts = requireMapping(CLICKHOUSE_LAYERS, layer);
        // 先删过期事实，再按同一业务时间边界删除确认；不独立配置可能漂移的第二个期限。
        if (MarketDataTables.FEATURE_FACTS.equals(facts.table())) {
            return List.of(facts, new LayerTableMapping(MarketDataTables.FEATURE_PUBLICATIONS, "feature_ts"));
        }
        return List.of(facts);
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

    private record UsageSnapshot(Long mysqlBytes, Long clickhouseBytes, Long kafkaBytes, Long lakehouseBytes,
            Long dockerWslBytes) {
        long totalBytes() {
            return Stream.of(mysqlBytes, clickhouseBytes, kafkaBytes, lakehouseBytes)
                    .filter(Objects::nonNull).mapToLong(Long::longValue).sum();
        }

        boolean complete() {
            return mysqlBytes != null && clickhouseBytes != null && kafkaBytes != null && lakehouseBytes != null;
        }
    }
}
