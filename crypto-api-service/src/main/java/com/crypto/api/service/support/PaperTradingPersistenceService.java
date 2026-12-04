package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.Trade;
import com.crypto.api.entity.PaperTradingPosition;
import com.crypto.api.entity.PaperTradingTrade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.PaperTradingPositionMapper;
import com.crypto.api.repository.PaperTradingTradeMapper;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.utils.DateTimeUtil;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
public class PaperTradingPersistenceService {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_STOPPED = "STOPPED";
    /** 软删除：行与成交保留（审计、回测来源链），但对列表、详情、喂数与调度不可见。 */
    public static final String STATUS_DELETED = "DELETED";

    static final long MAX_PAGE_SIZE = 100L;

    private final PaperTradingPositionMapper positionMapper;
    private final PaperTradingTradeMapper tradeMapper;
    private final ObjectMapper objectMapper;

    public PaperTradingPersistenceService(PaperTradingPositionMapper positionMapper,
            PaperTradingTradeMapper tradeMapper,
            ObjectMapper objectMapper) {
        this.positionMapper = positionMapper;
        this.tradeMapper = tradeMapper;
        this.objectMapper = objectMapper;
    }

    @Transactional(transactionManager = "mysqlTransactionManager")
    public void saveSnapshot(PaperTradingSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        try {
            PaperTradingPosition existing = selectAccessiblePosition(snapshot.getAccountId());
            Long tenantId = existing == null ? CurrentUserContext.requireTenantId() : existing.getTenantId();
            Long ownerId = existing == null ? CurrentUserContext.userIdOrNull() : existing.getUserId();
            int persistedTradeCount = existing == null || existing.getTradeCount() == null
                    ? 0
                    : Math.max(0, existing.getTradeCount());
            if (existing != null && snapshot.getFeedProgress() == null && existing.getFeedProgressJson() != null) {
                // 调试写入不抹掉最后一次实时检查和已记录的恢复历史。
                snapshot.setFeedProgress(readRequiredJson(existing.getFeedProgressJson(), PaperTradingFeedProgress.class, "feed progress"));
            }
            PaperTradingPosition entity = toPositionEntity(snapshot, tenantId, ownerId);
            if (existing == null) {
                positionMapper.insert(entity);
            } else {
                entity.setId(existing.getId());
                entity.setCreatedAt(existing.getCreatedAt());
                entity.setLastFeedAttemptAt(existing.getLastFeedAttemptAt());
                // 状态只由 changeStatus 改变；引擎快照恒报 RUNNING，不能借保存把停止的账户改回运行。
                entity.setStatus(existing.getStatus());
                // 来源只在由受权回测创建时写入；后续实时快照不得丢失审计链。
                entity.setSourceBacktestRunId(existing.getSourceBacktestRunId());
                entity.setSourceDataVersion(existing.getSourceDataVersion());
                entity.setSourceCodeVersion(existing.getSourceCodeVersion());
                entity.setSourceOwnerKey(existing.getSourceOwnerKey());
                positionMapper.updateById(entity);
            }
            appendNewTrades(snapshot, persistedTradeCount);
        } catch (Exception ex) {
            log.warn("Save paper trading snapshot failed: accountId={}, reason={}",
                    snapshot.getAccountId(), ex.getClass().getSimpleName());
            throw ex instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new RuntimeException("save paper trading snapshot failed", ex);
        }
    }

    /**
     * 按当前归属查找回测来源账户。已删除的账户仍占用唯一键，续建统一拒绝。
     */
    public PaperTradingSnapshot findAccessibleSnapshotBySourceRun(String sourceRunId) {
        if (sourceRunId == null || sourceRunId.isBlank()) {
            return null;
        }
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getSourceBacktestRunId, sourceRunId)
                .eq(PaperTradingPosition::getTenantId, CurrentUserContext.requireTenantId())
                .eq(PaperTradingPosition::getSourceOwnerKey, sourceOwnerKey(CurrentUserContext.userIdOrNull()));
        wrapper.last("LIMIT 1");
        PaperTradingPosition position = positionMapper.selectOne(wrapper);
        if (position == null) {
            return null;
        }
        if (STATUS_DELETED.equals(position.getStatus())) {
            throw new BusinessException(BizCode.RESOURCE_CONFLICT,
                    "the paper trading account created from this backtest run was deleted");
        }
        return toSnapshot(position);
    }

    /**
     * 在持有数据库行锁的情况下加载账户。调用方必须在应用下一根 K 线的事务内调用；
     * 仅在读取期间加锁仍会允许两个请求线程互相覆盖状态。
     */
    public PaperTradingEngine loadEngineForUpdate(String accountId) {
        PaperTradingPosition position = selectAccessiblePositionForUpdate(accountId);
        requireRunning(position);
        return restoreEngine(position);
    }

    /**
     * 当前用户的账户列表：当前租户内属于本人（或无归属）且未删除的账户，按更新时间倒序。
     * 管理员同样只列自己的账户；按 accountId 打开他人账户仍走 {@link #loadSnapshot(String)} 的规则。
     */
    public PageResult<PaperTradingAccountSummary> listAccessibleAccounts(long current, long size) {
        if (current < 1) {
            throw new BusinessException(BizCode.INVALID_PARAMETER, "current must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException(BizCode.INVALID_PARAMETER,
                    "size must be between 1 and " + MAX_PAGE_SIZE);
        }
        Long userId = CurrentUserContext.userIdOrNull();
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getTenantId, CurrentUserContext.requireTenantId())
                .and(qw -> qw.isNull(PaperTradingPosition::getUserId).or().eq(PaperTradingPosition::getUserId, userId))
                .ne(PaperTradingPosition::getStatus, STATUS_DELETED)
                .orderByDesc(PaperTradingPosition::getUpdatedAt)
                .orderByDesc(PaperTradingPosition::getId);
        Page<PaperTradingPosition> page = positionMapper.selectPage(new Page<>(current, size), wrapper);
        List<PaperTradingAccountSummary> records = new ArrayList<>();
        for (PaperTradingPosition position : page.getRecords()) {
            records.add(toSummary(position));
        }
        return PageResult.of(page.getCurrent(), page.getSize(), page.getTotal(), records);
    }

    /**
     * 在行锁下改变账户状态（停止或软删除）。与喂数共用同一把行锁，
     * 因此不会出现「喂数读到 RUNNING、停止提交后又被喂数的保存覆盖」的交错。
     * 找不到（含已删除、无权访问）为 404；目标状态与当前相同时幂等。
     */
    @Transactional(transactionManager = "mysqlTransactionManager")
    public PaperTradingSnapshot stopAccount(String accountId) {
        return toSnapshot(changeStatus(accountId, STATUS_STOPPED));
    }

    /** 软删除不需要恢复交易引擎；损坏的账户也必须能退出自动推进。 */
    @Transactional(transactionManager = "mysqlTransactionManager")
    public void deleteAccount(String accountId) {
        changeStatus(accountId, STATUS_DELETED);
    }

    private PaperTradingPosition changeStatus(String accountId, String status) {
        PaperTradingPosition position = selectAccessiblePositionForUpdate(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        if (!status.equals(position.getStatus())) {
            position.setStatus(status);
            position.setUpdatedAt(DateTimeUtil.nowUtc());
            positionMapper.updateById(position);
        }
        return position;
    }

    private static void requireRunning(PaperTradingPosition position) {
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        if (STATUS_DELETED.equals(position.getStatus())) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        if (!STATUS_RUNNING.equals(position.getStatus())) {
            throw new BusinessException(BizCode.PAPER_ACCOUNT_STOPPED, "paper trading account is stopped");
        }
    }

    private static void requireRealtime(PaperTradingPosition position) {
        requireRunning(position);
        if (!"REALTIME".equals(position.getFeedMode())) {
            throw new BusinessException(BizCode.RESOURCE_CONFLICT,
                    "paper trading account is not in realtime mode");
        }
    }

    private PaperTradingAccountSummary toSummary(PaperTradingPosition position) {
        BacktestResult result = readResult(position);
        return PaperTradingAccountSummary.builder()
                .accountId(position.getAccountId())
                .symbol(position.getSymbol())
                .strategyType(position.getStrategyType())
                .status(position.getStatus())
                .feedMode(position.getFeedMode())
                .interval(position.getInterval())
                .initialCash(position.getInitialCash())
                .finalCapital(result == null ? null : result.getFinalCapital())
                .totalReturn(result == null ? null : result.getTotalReturn())
                .totalTrades(result == null ? null : result.getTotalTrades())
                .lastBarTimestamp(position.getLastBarTimestamp())
                .sourceBacktestRunId(position.getSourceBacktestRunId())
                .createdAt(epochMillisOrNull(position.getCreatedAt()))
                .updatedAt(epochMillisOrNull(position.getUpdatedAt()))
                .build();
    }

    private static Long epochMillisOrNull(LocalDateTime utc) {
        return utc == null ? null : DateTimeUtil.utcDateTimeToInstant(utc).toEpochMilli();
    }

    private PaperTradingEngine restoreEngine(PaperTradingPosition position) {
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        PaperTradingSnapshot snapshot = toSnapshot(position);
        return PaperTradingEngine.restore(position.getAccountId(), position.getSymbol(),
                position.getStrategyType(), snapshot.getParams(), snapshot.getEngineState(),
                new PaperTradingEngine.FeedState(position.getFeedMode(), position.getInterval(),
                        position.getLastSignal(), position.getSignalSource(), position.getDataSource(),
                        position.getDataFreshnessMs()));
    }

    public PaperTradingSnapshot loadSnapshot(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        return toSnapshot(position);
    }

    public String requireAccessibleAccountId(String accountId) {
        PaperTradingPosition position = positionMapper.selectOne(accessiblePositionQuery(accountId)
                .select(PaperTradingPosition::getAccountId).last("LIMIT 1"));
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        return position.getAccountId();
    }

    /** 仅供后台推进使用；准备与提交均确认账户仍选择自动推进。 */
    public PaperTradingSnapshot loadSnapshotSystem(String accountId) {
        PaperTradingPosition position = selectSystemPosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        requireRealtime(position);
        return toSnapshot(position);
    }

    /** 已在事务外编码的账户及新增成交；不得在提交之后继续修改。 */
    public record PreparedFeed(PaperTradingPosition position, List<PaperTradingTrade> trades,
            Long expectedLastBarTimestamp, int expectedTradeCount) {
        public PreparedFeed {
            trades = List.copyOf(trades);
        }
    }

    public PreparedFeed prepareFeed(Long expectedLastBarTimestamp, int previousCount, PaperTradingSnapshot next) {
        try {
            List<PaperTradingTrade> trades = new ArrayList<>();
            List<Trade> all = next.getResult().getTrades();
            if (all.size() < previousCount) {
                throw new IllegalStateException("Prepared paper trading feed lost historical trades");
            }
            for (int index = previousCount; index < all.size(); index++) {
                trades.add(toTradeEntity(next.getAccountId(), index, all.get(index), DateTimeUtil.nowUtc()));
            }
            return new PreparedFeed(toPositionEntity(next, null, null), trades,
                    expectedLastBarTimestamp, previousCount);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Paper trading feed could not be serialized", invalid);
        }
    }

    /** 写事务只核对起点与授权并提交本地数据；行情、计算及序列化均已完成。 */
    @Transactional(transactionManager = "mysqlTransactionManager")
    public void commitFeed(PreparedFeed prepared) {
        commitFeed(prepared, false);
    }

    @Transactional(transactionManager = "mysqlTransactionManager")
    public void commitFeedSystem(PreparedFeed prepared) {
        commitFeed(prepared, true);
    }

    private void commitFeed(PreparedFeed prepared, boolean systemLookup) {
        PaperTradingPosition next = prepared.position();
        PaperTradingPosition current = systemLookup
                ? selectSystemPositionForUpdate(next.getAccountId())
                : selectAccessiblePositionForUpdate(next.getAccountId());
        if (systemLookup) {
            requireRealtime(current);
        } else {
            requireRunning(current);
        }
        int currentCount = current.getTradeCount() == null ? 0 : current.getTradeCount();
        if (!Objects.equals(current.getLastBarTimestamp(), prepared.expectedLastBarTimestamp())
                || currentCount != prepared.expectedTradeCount()) {
            throw new BusinessException(BizCode.RESOURCE_CONFLICT,
                    "paper trading account advanced while the feed was being prepared; refresh and retry");
        }
        next.setId(current.getId());
        next.setTenantId(current.getTenantId());
        next.setUserId(current.getUserId());
        next.setCreatedAt(current.getCreatedAt());
        next.setLastFeedAttemptAt(current.getLastFeedAttemptAt());
        next.setUpdatedAt(DateTimeUtil.nowUtc());
        next.setStatus(current.getStatus());
        next.setSourceBacktestRunId(current.getSourceBacktestRunId());
        next.setSourceDataVersion(current.getSourceDataVersion());
        next.setSourceCodeVersion(current.getSourceCodeVersion());
        next.setSourceOwnerKey(current.getSourceOwnerKey());
        if (positionMapper.updateById(next) != 1) {
            throw new IllegalStateException("Paper trading feed lost its locked account");
        }
        for (PaperTradingTrade trade : prepared.trades()) {
            tradeMapper.insert(trade);
        }
    }

    public List<Trade> listTrades(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        LambdaQueryWrapper<PaperTradingTrade> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingTrade::getAccountId, accountId)
                .orderByAsc(PaperTradingTrade::getTradeIndex);
        List<PaperTradingTrade> rows = tradeMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Trade> trades = new ArrayList<>();
        for (PaperTradingTrade row : rows) {
            trades.add(Trade.builder()
                    .timestamp(row.getTimestampMs() == null ? 0L : row.getTimestampMs())
                    .type(row.getType())
                    .price(row.getPrice())
                    .quantity(row.getQuantity())
                    .profit(row.getProfit())
                    .signal(row.getSignal())
                    .calculationMode(row.getCalculationMode())
                    .calculatedAt(row.getCalculatedAt())
                    .build());
        }
        return trades;
    }

    /**
     * 自动喂数候选：选择实时模式（feed_mode=REALTIME）且运行中的账户，
     * 按最近尝试时间轮转，失败账户也不阻塞后续账户；同刻以 id 稳定排序。
     * limit 即调度器单轮上限。系统级查询，不做用户上下文过滤——
     * 仅供 PaperTradingAutoFeedScheduler 使用。
     */
    public List<String> listRealtimeFeedCandidates(int limit) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getFeedMode, "REALTIME")
                .eq(PaperTradingPosition::getStatus, STATUS_RUNNING)
                .orderByAsc(PaperTradingPosition::getLastFeedAttemptAt)
                .orderByAsc(PaperTradingPosition::getId)
                .last("LIMIT " + Math.max(0, limit));
        List<PaperTradingPosition> rows = positionMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .map(PaperTradingPosition::getAccountId)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /** 在耗时读取之前独立提交尝试；不改动账户的成交、恢复进度与业务更新时间。 */
    @Transactional(transactionManager = "mysqlTransactionManager")
    public boolean recordRealtimeFeedAttempt(String accountId) {
        return positionMapper.recordRealtimeFeedAttempt(accountId) == 1;
    }

    private PaperTradingPosition selectSystemPositionForUpdate(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId).last("LIMIT 1 FOR UPDATE");
        return positionMapper.selectOne(wrapper);
    }

    private PaperTradingPosition selectAccessiblePositionForUpdate(String accountId) {
        return positionMapper.selectOne(accessiblePositionQuery(accountId).last("LIMIT 1 FOR UPDATE"));
    }

    private PaperTradingSnapshot toSnapshot(PaperTradingPosition position) {
        BacktestParams params = readParams(position);
        BacktestTradingEngine.State state = readEngineState(position);
        BacktestResult result = readResult(position);
        validateStoredInterval(position.getInterval());
        if (result != null && !objectMapper.valueToTree(state.getResult()).equals(objectMapper.valueToTree(result))) {
            throw new IllegalStateException("Persisted paper trading result does not match its engine state");
        }
        return PaperTradingSnapshot.builder()
                    .accountId(position.getAccountId())
                    .symbol(position.getSymbol())
                    .strategyType(position.getStrategyType())
                    .status(position.getStatus())
                    .advisoryOnly(true)
                    .initialCash(position.getInitialCash())
                    .result(result)
                    .feedMode(position.getFeedMode())
                    .interval(position.getInterval() == null ? params.getInterval() : position.getInterval())
                    .lastBarTimestamp(position.getLastBarTimestamp())
                    .signal(position.getLastSignal())
                    .signalSource(position.getSignalSource())
                    .dataSource(position.getDataSource())
                    .dataFreshnessMs(position.getDataFreshnessMs())
                    .feedProgress(position.getFeedProgressJson() == null ? null
                            : readRequiredJson(position.getFeedProgressJson(), PaperTradingFeedProgress.class, "feed progress"))
                    .sourceBacktestRunId(position.getSourceBacktestRunId())
                    .sourceDataVersion(position.getSourceDataVersion())
                    .sourceCodeVersion(position.getSourceCodeVersion())
                    .engineState(state)
                    .params(params)
                    .feeRate(params.getFeeRate())
                    .slippageBps(params.getSlippageBps())
                    .positionSize(params.getPositionSize())
                    .updatedAt(epochMillisOrNull(position.getUpdatedAt()))
                    .build();
    }

    private BacktestParams readParams(PaperTradingPosition position) {
        BacktestParams params = readRequiredJson(position.getParamsJson(), BacktestParams.class, "parameters");
        if (params.getInitialCash() == null || params.getInitialCash().signum() <= 0) {
            throw new IllegalStateException("Persisted paper trading initial capital is missing or invalid");
        }
        validateStoredInterval(params.getInterval());
        return params;
    }

    private static void validateStoredInterval(String interval) {
        try {
            PaperTradingInterval.parse(interval);
        } catch (BusinessException invalid) {
            throw new IllegalStateException("Persisted paper trading interval is unsupported", invalid);
        }
    }

    private BacktestTradingEngine.State readEngineState(PaperTradingPosition position) {
        var json = readRequiredJson(position.getEngineStateJson(), JsonNode.class, "engine state");
        validateStoredResult(json.path("result"));
        try {
            var state = objectMapper.treeToValue(json, BacktestTradingEngine.State.class);
            if (state.getCash() == null || state.getPosition() == null || state.getQuantity() == null
                    || state.getPositionCost() == null || state.getTotalFees() == null || state.getTotalSlippage() == null
                    || state.getReturns() == null || state.getPreviousSignal() == null) {
                throw new IllegalStateException("Persisted paper trading engine state is incomplete");
            }
            return state;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Persisted paper trading engine state could not be decoded", invalid);
        }
    }

    private BacktestResult readResult(PaperTradingPosition position) {
        String json = position.getResultJson();
        if (json == null || json.isBlank()) return null;
        try {
            var result = objectMapper.readTree(json);
            validateStoredResult(result);
            return objectMapper.treeToValue(result, BacktestResult.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Persisted paper trading result could not be decoded", invalid);
        }
    }

    private static void validateStoredResult(JsonNode result) {
        // DTO 默认集合不能证明事实曾被保存；两份结果使用同一持久化协议。
        if (!result.isObject() || !result.path("trades").isArray() || !result.path("equityCurve").isArray()
                || !result.path("finalCapital").isNumber()) {
            throw new IllegalStateException("Persisted paper trading result is incomplete");
        }
    }

    private <T> T readRequiredJson(String json, Class<T> type, String field) {
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("Persisted paper trading " + field + " is missing");
        }
        try {
            T value = objectMapper.readValue(json, type);
            if (value == null) {
                throw new IllegalStateException("Persisted paper trading " + field + " must be an object");
            }
            return value;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Persisted paper trading " + field + " could not be decoded", invalid);
        }
    }

    private PaperTradingPosition selectSystemPosition(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId).last("LIMIT 1");
        return positionMapper.selectOne(wrapper);
    }

    private PaperTradingPosition selectAccessiblePosition(String accountId) {
        return positionMapper.selectOne(accessiblePositionQuery(accountId).last("LIMIT 1"));
    }

    private LambdaQueryWrapper<PaperTradingPosition> accessiblePositionQuery(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId)
                .eq(PaperTradingPosition::getTenantId, CurrentUserContext.requireTenantId())
                .ne(PaperTradingPosition::getStatus, STATUS_DELETED);
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(PaperTradingPosition::getUserId).or().eq(PaperTradingPosition::getUserId, userId));
        }
        return wrapper;
    }

    private static String sourceOwnerKey(Long userId) {
        return userId == null ? "SYSTEM" : "USER:" + userId;
    }

    private PaperTradingPosition toPositionEntity(PaperTradingSnapshot snapshot, Long tenantId, Long ownerId)
            throws JsonProcessingException {
        BacktestResult result = snapshot.getResult();
        LocalDateTime now = DateTimeUtil.nowUtc();
        return PaperTradingPosition.builder()
                .accountId(snapshot.getAccountId())
                .tenantId(tenantId)
                .userId(ownerId)
                .symbol(snapshot.getSymbol())
                .strategyType(snapshot.getStrategyType())
                .status(snapshot.getStatus())
                .initialCash(snapshot.getInitialCash())
                .tradeCount(result == null || result.getTrades() == null ? 0 : result.getTrades().size())
                .feedMode(snapshot.getFeedMode())
                .interval(snapshot.getInterval())
                .lastBarTimestamp(snapshot.getLastBarTimestamp())
                .lastSignal(snapshot.getSignal())
                .signalSource(snapshot.getSignalSource())
                .dataSource(snapshot.getDataSource())
                .dataFreshnessMs(snapshot.getDataFreshnessMs())
                .feedProgressJson(snapshot.getFeedProgress() == null ? null
                        : objectMapper.writeValueAsString(snapshot.getFeedProgress()))
                .sourceBacktestRunId(snapshot.getSourceBacktestRunId())
                .sourceDataVersion(snapshot.getSourceDataVersion())
                .sourceCodeVersion(snapshot.getSourceCodeVersion())
                .sourceOwnerKey(snapshot.getSourceBacktestRunId() == null
                        ? null
                        : sourceOwnerKey(ownerId))
                .paramsJson(objectMapper.writeValueAsString(snapshot.getParams()))
                .engineStateJson(objectMapper.writeValueAsString(snapshot.getEngineState()))
                .resultJson(objectMapper.writeValueAsString(result))
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void appendNewTrades(PaperTradingSnapshot snapshot, int persistedTradeCount) {
        BacktestResult result = snapshot.getResult();
        if (result == null || result.getTrades() == null || result.getTrades().size() <= persistedTradeCount) {
            return;
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        for (int i = persistedTradeCount; i < result.getTrades().size(); i++) {
            Trade trade = result.getTrades().get(i);
            tradeMapper.insert(toTradeEntity(snapshot.getAccountId(), i, trade, now));
        }
    }

    private static PaperTradingTrade toTradeEntity(String accountId, int index, Trade trade, LocalDateTime createdAt) {
        return PaperTradingTrade.builder().accountId(accountId).tradeIndex(index)
                .timestampMs(trade.getTimestamp()).type(trade.getType()).price(trade.getPrice())
                .quantity(trade.getQuantity()).profit(trade.getProfit()).signal(trade.getSignal())
                .calculationMode(trade.getCalculationMode()).calculatedAt(trade.getCalculatedAt())
                .createdAt(createdAt).build();
    }
}
