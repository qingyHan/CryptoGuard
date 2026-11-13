package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.entity.BacktestRun;
import com.crypto.api.entity.BacktestRunTag;
import com.crypto.api.repository.BacktestRunMapper;
import com.crypto.api.repository.BacktestRunTagMapper;
import com.crypto.api.port.outbound.BuildIdentityProvider;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.backtest.BacktestJob;
import com.crypto.api.service.backtest.BacktestJobStore;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * 回测运行持久化服务
 * <p>
 * 负责将回测运行结果、参数快照和标签写入 MySQL，
 * 并提供跨租户访问控制校验。
 * </p>
 */
@Service
public class BacktestRunPersistenceService {

    /** {@code backtest_runs.result_json} 为 MEDIUMTEXT，最大 16,777,215 字节 */
    static final int RESULT_JSON_MAX_BYTES = 16_777_215;

    private final BacktestRunMapper backtestRunMapper;
    private final BacktestRunTagMapper backtestRunTagMapper;
    private final BuildIdentityProvider buildIdentityProvider;
    private final ObjectMapper objectMapper;
    private final BacktestRunSchemaSupport schemaSupport;
    private final BacktestJobStore jobStore;

    public BacktestRunPersistenceService(BacktestRunMapper backtestRunMapper,
                                          BacktestRunTagMapper backtestRunTagMapper,
                                          BuildIdentityProvider buildIdentityProvider,
                                          ObjectMapper objectMapper,
                                          BacktestRunSchemaSupport schemaSupport,
                                          BacktestJobStore jobStore) {
        this.backtestRunMapper = backtestRunMapper;
        this.backtestRunTagMapper = backtestRunTagMapper;
        this.buildIdentityProvider = buildIdentityProvider;
        this.objectMapper = objectMapper;
        this.schemaSupport = schemaSupport;
        this.jobStore = jobStore;
    }

    /**
     * 持久化回测运行结果。
     *
     * <p>调用者将完成状态暴露给客户端之前必须确认此操作成功。运行、参数快照和标签
     * 是后续授权读取及从回测创建模拟盘的可信来源，因此任一写入失败都必须回滚并向上
     * 传播，不能把仅内存结果伪装成已完成的持久化运行。</p>
     */
    @Transactional(transactionManager = "mysqlTransactionManager")
    public void persistRun(String runId, BacktestParams params, BacktestResult result, BacktestDataMeta dataMeta) {
        writeRun(runId, params, result, dataMeta);
    }

    /** 任务成功引用、运行与来源标签在同一 MySQL 事务中提交，不向外暴露中间状态。 */
    @Transactional(transactionManager = "mysqlTransactionManager")
    public void persistJobRun(String jobId, String runId, BacktestParams params, BacktestResult result,
            BacktestDataMeta dataMeta) {
        BacktestJob.RunRef run = new BacktestJob.RunRef(runId, dataMeta.dataSource, dataMeta.engineMode,
                dataMeta.dataVersion);
        if (!jobStore.markSucceeded(jobId, run, DateTimeUtil.nowUtc())) {
            throw new CancellationException("backtest job is no longer ready to commit");
        }
        writeRun(runId, params, result, dataMeta);
    }

    private void writeRun(String runId, BacktestParams params, BacktestResult result, BacktestDataMeta dataMeta) {
        if (!schemaSupport.isResultJsonColumnAvailable()) {
            throw new IllegalStateException("Backtest result schema is unavailable; apply the MySQL migrations first");
        }
        Long tenantId = CurrentUserContext.requireTenantId();
        Long userId = CurrentUserContext.userIdOrNull();
        LocalDateTime start = toDateTime(params.getStartTime());
        LocalDateTime end = toDateTime(params.getEndTime());
        // 执行前已校验必填（FR-12）；这里不再以 10000 顶替
        BigDecimal initialCash = java.util.Objects.requireNonNull(params.getInitialCash(), "initialCash");
        BigDecimal finalCash = BigDecimal.valueOf(result.getFinalCapital());
        String paramsSnapshot = buildParamsSnapshot(params);
        String dataSnapshot = buildDataSnapshot(params, dataMeta);
        String resultSnapshot = resultJson(result);
        String codeVersion = buildIdentityProvider.getCodeVersion();
        String buildTime = buildIdentityProvider.getBuildTime();
        String paramsHash = computeParamsHash(paramsSnapshot, dataSnapshot, codeVersion);
        if (dataMeta != null) {
            dataMeta.codeVersion = codeVersion;
            dataMeta.buildTime = buildTime;
            dataMeta.paramsHash = paramsHash;
        }

        BacktestRun run = BacktestRun.builder()
                .runId(runId)
                .tenantId(tenantId)
                .userId(userId)
                .strategyType(params.getStrategyType())
                .symbol(params.getSymbol())
                .intervalVal(dataMeta != null ? dataMeta.interval : null)
                .startTime(start)
                .endTime(end)
                .initialCash(initialCash)
                .finalCash(finalCash)
                .totalReturn(BigDecimal.valueOf(result.getTotalReturn()))
                .maxDrawdown(BigDecimal.valueOf(result.getMaxDrawdown()))
                .sharpeRatio(BigDecimal.valueOf(result.getSharpeRatio()))
                .paramsJson(paramsSnapshot)
                .dataSnapshot(dataSnapshot)
                .resultJson(resultSnapshot)
                .codeVersion(codeVersion)
                .status("SUCCESS")
                .createdAt(DateTimeUtil.nowUtc())
                .updatedAt(DateTimeUtil.nowUtc())
                .build();
        backtestRunMapper.insert(run);
        persistRunTags(runId, params, dataMeta);
    }

    /**
     * 从持久层读取回测结果。
     *
     * <p>若历史记录尚未保存完整结果，则回退到摘要结果，避免旧数据完全不可读。</p>
     */
    public BacktestResult loadPersistedResult(String runId) {
        return restoreResult(loadRunById(runId));
    }

    /**
     * 校验当前用户是否有权限访问指定的回测运行
     */
    /** 数据库故障时上抛（N-18：此前返回 false，故障显示成「找不到运行」）。 */
    public boolean canAccessRun(String runId) {
        Long tenantId = CurrentUserContext.requireTenantId();
        Long userId = CurrentUserContext.userIdOrNull();
        var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BacktestRun>();
        wrapper.eq(BacktestRun::getRunId, runId).eq(BacktestRun::getTenantId, tenantId);
        if (!CurrentUserContext.isAdmin()) {
            wrapper.and(qw -> qw.isNull(BacktestRun::getUserId).or().eq(BacktestRun::getUserId, userId));
        }
        return backtestRunMapper.selectOne(wrapper) != null;
    }

    /**
     * 一次运行的标签（数据版本、参数哈希、代码版本、费率……），按键排序（FR-15）。调用方先校验访问权；
     * 数据库故障上抛，不当作「没有标签」。
     */
    public Map<String, String> loadRunTags(String runId) {
        var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BacktestRunTag>();
        wrapper.eq(BacktestRunTag::getRunId, runId).orderByAsc(BacktestRunTag::getTagKey);
        Map<String, String> tags = new java.util.LinkedHashMap<>();
        for (BacktestRunTag tag : backtestRunTagMapper.selectList(wrapper)) {
            tags.put(tag.getTagKey(), tag.getTagValue());
        }
        return tags;
    }

    /**
     * 查询当前用户最近的回测运行摘要列表。
     *
     * <p>仅返回轻量字段（不含 resultJson/paramsJson），用于历史列表和多 Run 对比选择。</p>
     */
    public java.util.List<Map<String, Object>> listRecentRuns(int limit) {
        // 查询失败直接上抛，由全局异常处理返回错误；不能把故障伪装成空列表（FR-14）。
        Long tenantId = CurrentUserContext.requireTenantId();
        Long userId = CurrentUserContext.userIdOrNull();
        int safeLimit = Math.max(1, Math.min(limit, 50));
        var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BacktestRun>();
        wrapper.eq(BacktestRun::getTenantId, tenantId)
                .select(BacktestRun::getRunId, BacktestRun::getStrategyType, BacktestRun::getSymbol,
                        BacktestRun::getIntervalVal, BacktestRun::getStartTime, BacktestRun::getEndTime,
                        BacktestRun::getInitialCash, BacktestRun::getFinalCash, BacktestRun::getTotalReturn,
                        BacktestRun::getMaxDrawdown, BacktestRun::getSharpeRatio, BacktestRun::getStatus,
                        BacktestRun::getCreatedAt);
        if (!CurrentUserContext.isAdmin()) {
            wrapper.and(qw -> qw.isNull(BacktestRun::getUserId).or().eq(BacktestRun::getUserId, userId));
        }
        wrapper.orderByDesc(BacktestRun::getCreatedAt).last("LIMIT " + safeLimit);
        java.util.List<BacktestRun> runs = backtestRunMapper.selectList(wrapper);
        java.util.List<Map<String, Object>> result = new ArrayList<>();
        for (BacktestRun run : runs) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("runId", run.getRunId());
            row.put("strategyType", run.getStrategyType());
            row.put("symbol", run.getSymbol());
            row.put("interval", run.getIntervalVal());
            row.put("startTime", run.getStartTime());
            row.put("endTime", run.getEndTime());
            row.put("initialCash", run.getInitialCash());
            row.put("finalCash", run.getFinalCash());
            row.put("totalReturn", run.getTotalReturn());
            row.put("maxDrawdown", run.getMaxDrawdown());
            row.put("sharpeRatio", run.getSharpeRatio());
            row.put("status", run.getStatus());
            row.put("createdAt", run.getCreatedAt());
            result.add(row);
        }
        return result;
    }

    /**
     * 读取当前用户可访问、已成功持久化的回测来源。
     *
     * <p>创建模拟盘时只能使用此持久化快照，不能回退到进程内缓存或浏览器回传参数。</p>
     */
    public BacktestRunSource loadAccessibleSuccessfulSource(String runId) {
        if (!canAccessRun(runId)) {
            return null;
        }
        BacktestRun run = loadRunById(runId);
        if (run == null || !"SUCCESS".equals(run.getStatus()) || run.getParamsJson() == null || run.getParamsJson().isBlank()) {
            return null;
        }
        try {
            BacktestParams params = objectMapper.readValue(run.getParamsJson(), BacktestParams.class);
            if (params == null || params.getSymbol() == null || params.getSymbol().isBlank()) {
                throw new IllegalStateException("Persisted backtest parameters are invalid: " + runId);
            }
            return new BacktestRunSource(run.getRunId(), params, extractDataVersion(run.getDataSnapshot()), run.getCodeVersion());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Persisted backtest parameters could not be decoded: " + runId, ex);
        }
    }

    private String extractDataVersion(String dataSnapshot) {
        if (dataSnapshot == null || dataSnapshot.isBlank()) {
            return "UNKNOWN";
        }
        try {
            var snapshot = objectMapper.readTree(dataSnapshot);
            if (!snapshot.isObject()) {
                throw new IllegalStateException("Persisted backtest manifest must be an object");
            }
            var version = snapshot.get("dataVersion");
            if (version == null || version.isNull()) {
                return "UNKNOWN";
            }
            if (!version.isTextual()) {
                throw new IllegalStateException("Persisted backtest data version must be text");
            }
            String value = version.textValue();
            return value.isBlank() ? "UNKNOWN" : value;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Persisted backtest manifest could not be decoded", ex);
        }
    }

    public record BacktestRunSource(String runId, BacktestParams params, String dataVersion, String codeVersion) {
    }

    // ---- private helpers ----

    private BacktestRun loadRunById(String runId) {
        var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BacktestRun>();
        wrapper.eq(BacktestRun::getRunId, runId).last("LIMIT 1");
        return backtestRunMapper.selectOne(wrapper);
    }

    private BacktestResult restoreResult(BacktestRun run) {
        if (run == null) {
            return null;
        }

        String resultJson = run.getResultJson();
        if (resultJson != null && !resultJson.isBlank()) {
            try {
                BacktestResult parsed = objectMapper.readValue(resultJson, BacktestResult.class);
                if (parsed == null) {
                    throw new IllegalStateException("Persisted backtest result must be an object: " + run.getRunId());
                }
                if (parsed.getTrades() == null) {
                    parsed.setTrades(new ArrayList<>());
                }
                if (parsed.getEquityCurve() == null) {
                    parsed.setEquityCurve(new ArrayList<>());
                }
                return parsed;
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Persisted backtest result could not be decoded: " + run.getRunId(), ex);
            }
        }

        return BacktestResult.builder()
                .strategyName(run.getStrategyType())
                .totalReturn(toDouble(run.getTotalReturn()))
                .maxDrawdown(toDouble(run.getMaxDrawdown()))
                .sharpeRatio(toDouble(run.getSharpeRatio()))
                .finalCapital(toDouble(run.getFinalCash()))
                .trades(new ArrayList<>())
                .equityCurve(new ArrayList<>())
                .build();
    }

    private void persistRunTags(String runId, BacktestParams params, BacktestDataMeta dataMeta) {
        if (params == null) {
            return;
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        if (dataMeta != null) {
            insertTagIfPresent(runId, "data_version", dataMeta.dataVersion, now);
            insertTag(runId, "engine_mode", dataMeta.engineMode, now);
            insertTag(runId, "data_source", dataMeta.dataSource, now);
            insertTag(runId, "data_count", String.valueOf(dataMeta.dataCount), now);
            if (dataMeta.rawCount > 0) {
                insertTag(runId, "raw_count", String.valueOf(dataMeta.rawCount), now);
            }
            if (dataMeta.dataStart != null) {
                insertTag(runId, "data_start", formatDateTime(dataMeta.dataStart), now);
            }
            if (dataMeta.dataEnd != null) {
                insertTag(runId, "data_end", formatDateTime(dataMeta.dataEnd), now);
            }
            insertTagIfPresent(runId, "code_version", dataMeta.codeVersion, now);
            insertTagIfPresent(runId, "build_time", dataMeta.buildTime, now);
            insertTagIfPresent(runId, "params_hash", dataMeta.paramsHash, now);
        }
        if (params.getStrategyParams() != null && !params.getStrategyParams().isEmpty()) {
            String json = safeToJson(params.getStrategyParams());
            insertTag(runId, "strategy_params", json, now);
        }
        if (params.getFeeRate() != null) {
            insertTag(runId, "fee_rate", params.getFeeRate().toPlainString(), now);
        }
        if (params.getSlippageBps() != null) {
            insertTag(runId, "slippage_bps", String.valueOf(params.getSlippageBps()), now);
        }
        if (params.getPositionSize() != null) {
            insertTag(runId, "position_size", params.getPositionSize().toPlainString(), now);
        }
    }

    private void insertTag(String runId, String key, String value, LocalDateTime createdAt) {
        backtestRunTagMapper.insert(BacktestRunTag.builder()
                .runId(runId)
                .tagKey(key)
                .tagValue(value)
                .createdAt(createdAt)
                .build());
    }

    private void insertTagIfPresent(String runId, String key, String value, LocalDateTime createdAt) {
        if (value != null && !value.isBlank()) {
            insertTag(runId, key, value, createdAt);
        }
    }

    private String buildParamsSnapshot(BacktestParams params) {
        if (params == null) {
            return null;
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("symbol", params.getSymbol());
        snapshot.put("startTime", params.getStartTime());
        snapshot.put("endTime", params.getEndTime());
        snapshot.put("interval", params.getInterval());
        snapshot.put("engineMode", params.getEngineMode());
        snapshot.put("dataSource", params.getDataSource());
        snapshot.put("initialCash", params.getInitialCash());
        snapshot.put("strategyType", params.getStrategyType());
        snapshot.put("strategyParams", params.getStrategyParams());
        snapshot.put("feeRate", params.getFeeRate());
        snapshot.put("slippageBps", params.getSlippageBps());
        snapshot.put("positionSize", params.getPositionSize());
        return safeToJson(snapshot);
    }

    private String buildDataSnapshot(BacktestParams params, BacktestDataMeta meta) {
        if (params == null || meta == null) {
            return null;
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("symbol", params.getSymbol());
        snapshot.put("interval", meta.interval);
        snapshot.put("engineMode", meta.engineMode);
        snapshot.put("dataSource", meta.dataSource);
        snapshot.put("dataCount", meta.dataCount);
        snapshot.put("rawCount", meta.rawCount);
        snapshot.put("dataStart", meta.dataStart == null ? null : formatDateTime(meta.dataStart));
        snapshot.put("dataEnd", meta.dataEnd == null ? null : formatDateTime(meta.dataEnd));
        snapshot.put("dataVersion", meta.dataVersion);
        return safeToJson(snapshot);
    }

    /**
     * 序列化回测结果并检查是否放得进 {@code backtest_runs.result_json}（MEDIUMTEXT）。
     *
     * <p>超出时明确拒绝：截断会写入不可解析的 JSON，丢弃则让「已完成」的运行读不到成交与权益。</p>
     */
    private String resultJson(BacktestResult result) {
        if (result == null) return null;
        String json;
        try {
            json = objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Backtest result serialization failed", e);
        }
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > RESULT_JSON_MAX_BYTES) {
            throw new BusinessException(BizCode.BACKTEST_RESULT_TOO_LARGE,
                    "回测结果过大（" + bytes / (1024 * 1024) + " MB），超过可保存的上限 16 MB。请缩短时间范围后重试。");
        }
        return json;
    }

    private String safeToJson(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            // 快照是复现与授权读取的依据，不能用 toString() 冒充 JSON 写库。
            throw new IllegalStateException("Backtest snapshot serialization failed: "
                    + obj.getClass().getSimpleName(), e);
        }
    }

    private String computeParamsHash(String paramsSnapshot, String dataSnapshot, String codeVersion) {
        try {
            String seed = String.join("|", safe(paramsSnapshot), safe(dataSnapshot), safe(codeVersion));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hashed) {
                sb.append(String.format("%02x", b));
            }
            return sb.substring(0, 16);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String formatDateTime(LocalDateTime time) {
        return time == null ? null : time.toString();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private LocalDateTime toDateTime(long timestamp) {
        return DateTimeUtil.timestampToUtcDateTime(timestamp);
    }

    private double toDouble(BigDecimal value) {
        return value == null ? 0.0 : value.doubleValue();
    }

    /**
     * 回测数据元信息（数据来源、引擎模式、数据版本等）
     */
    public static class BacktestDataMeta {
        public String engineMode;
        public String dataSource;
        public String interval;
        public int dataCount;
        public int rawCount;
        public LocalDateTime dataStart;
        public LocalDateTime dataEnd;
        public String dataVersion;
        public String codeVersion;
        public String buildTime;
        public String paramsHash;
    }
}
