package com.crypto.api.service.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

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

    @Transactional
    public void saveSnapshot(PaperTradingSnapshot snapshot) {
        saveSnapshot(snapshot, false);
    }

    /** 系统调度路径：按 accountId 加载并保留原账户归属。 */
    @Transactional
    public void saveSnapshotSystem(PaperTradingSnapshot snapshot) {
        saveSnapshot(snapshot, true);
    }

    private void saveSnapshot(PaperTradingSnapshot snapshot, boolean systemLookup) {
        if (snapshot == null) {
            return;
        }
        try {
            PaperTradingPosition existing = systemLookup
                    ? selectSystemPosition(snapshot.getAccountId())
                    : selectAccessiblePosition(snapshot.getAccountId());
            if (systemLookup && existing == null) {
                throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
            }
            Long tenantId = existing == null ? CurrentUserContext.requireTenantId() : existing.getTenantId();
            Long ownerId = existing == null ? CurrentUserContext.userIdOrNull() : existing.getUserId();
            int persistedTradeCount = existing == null || existing.getTradeCount() == null
                    ? 0
                    : Math.max(0, existing.getTradeCount());
            PaperTradingPosition entity = toPositionEntity(snapshot, tenantId, ownerId);
            if (existing == null) {
                positionMapper.insert(entity);
            } else {
                entity.setId(existing.getId());
                entity.setCreatedAt(existing.getCreatedAt());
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
     * 按当前用户所属范围查找由指定回测运行创建的账户，用于幂等续建。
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
        return position == null ? null : toSnapshot(position);
    }

    public PaperTradingEngine loadEngine(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        return restoreEngine(position);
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
     * 当前用户的账户列表（FR-17）：当前租户内属于本人（或无归属）且未删除的账户，按更新时间倒序。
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
    @Transactional
    public PaperTradingSnapshot changeStatus(String accountId, String status) {
        if (!STATUS_STOPPED.equals(status) && !STATUS_DELETED.equals(status)) {
            throw new IllegalArgumentException("unsupported paper trading status change: " + status);
        }
        PaperTradingPosition position = selectAccessiblePositionForUpdate(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        if (!status.equals(position.getStatus())) {
            position.setStatus(status);
            position.setUpdatedAt(DateTimeUtil.nowUtc());
            positionMapper.updateById(position);
        }
        return toSnapshot(position);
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

    private PaperTradingAccountSummary toSummary(PaperTradingPosition position) {
        BacktestResult result;
        try {
            result = position.getResultJson() == null || position.getResultJson().isBlank()
                    ? null
                    : objectMapper.readValue(position.getResultJson(), BacktestResult.class);
        } catch (Exception ex) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "paper trading account result is invalid", ex);
        }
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
        try {
            BacktestParams params = objectMapper.readValue(position.getParamsJson(), BacktestParams.class);
            BacktestTradingEngine.State state = objectMapper.readValue(
                    position.getEngineStateJson(), BacktestTradingEngine.State.class);
            return PaperTradingEngine.restore(position.getAccountId(), position.getSymbol(),
                    position.getStrategyType(), params, state,
                    new PaperTradingEngine.FeedState(position.getFeedMode(), position.getInterval(),
                            position.getLastSignal(), position.getSignalSource(), position.getDataSource(),
                            position.getDataFreshnessMs()));
        } catch (Exception ex) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "paper trading account state is invalid", ex);
        }
    }

    public PaperTradingSnapshot loadSnapshot(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        return toSnapshot(position);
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
                    .build());
        }
        return trades;
    }

    /**
     * 自动喂数候选：至少手动实时喂过一次（feed_mode=REALTIME）的账户，
     * 按 updated_at 升序公平轮转，limit 即调度器单轮上限。系统级查询，不做用户上下文过滤——
     * 仅供 PaperTradingAutoFeedScheduler 使用。
     */
    public List<String> listRealtimeFeedCandidates(int limit) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getFeedMode, "REALTIME")
                .eq(PaperTradingPosition::getStatus, STATUS_RUNNING)
                .orderByAsc(PaperTradingPosition::getUpdatedAt)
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

    /**
     * 免用户上下文加载引擎——仅供调度器使用；请求路径必须继续走 loadEngine。
     */
    public PaperTradingEngine loadEngineSystem(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId).last("LIMIT 1");
        PaperTradingPosition position = positionMapper.selectOne(wrapper);
        return restoreEngine(position);
    }

    /** 系统调度器使用的 {@link #loadEngineForUpdate(String)} 变体。 */
    public PaperTradingEngine loadEngineSystemForUpdate(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId).last("LIMIT 1 FOR UPDATE");
        PaperTradingPosition position = positionMapper.selectOne(wrapper);
        // 候选查询与加锁之间账户可能被停止或删除，加锁后再确认一次
        requireRunning(position);
        return restoreEngine(position);
    }

    private PaperTradingPosition selectAccessiblePositionForUpdate(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId)
                .eq(PaperTradingPosition::getTenantId, CurrentUserContext.requireTenantId())
                .ne(PaperTradingPosition::getStatus, STATUS_DELETED);
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(PaperTradingPosition::getUserId).or().eq(PaperTradingPosition::getUserId, userId));
        }
        wrapper.last("LIMIT 1 FOR UPDATE");
        return positionMapper.selectOne(wrapper);
    }

    private PaperTradingSnapshot toSnapshot(PaperTradingPosition position) {
        try {
            BacktestParams params = objectMapper.readValue(position.getParamsJson(), BacktestParams.class);
            BacktestTradingEngine.State state = objectMapper.readValue(
                    position.getEngineStateJson(), BacktestTradingEngine.State.class);
            BacktestResult result = position.getResultJson() == null || position.getResultJson().isBlank()
                    ? null
                    : objectMapper.readValue(position.getResultJson(), BacktestResult.class);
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
        } catch (Exception ex) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "paper trading account snapshot is invalid", ex);
        }
    }

    private PaperTradingPosition selectSystemPosition(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId).last("LIMIT 1");
        return positionMapper.selectOne(wrapper);
    }

    private PaperTradingPosition selectAccessiblePosition(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId)
                .eq(PaperTradingPosition::getTenantId, CurrentUserContext.requireTenantId())
                .ne(PaperTradingPosition::getStatus, STATUS_DELETED);
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(PaperTradingPosition::getUserId).or().eq(PaperTradingPosition::getUserId, userId));
        }
        wrapper.last("LIMIT 1");
        return positionMapper.selectOne(wrapper);
    }

    private static String sourceOwnerKey(Long userId) {
        return userId == null ? "SYSTEM" : "USER:" + userId;
    }

    private PaperTradingPosition toPositionEntity(PaperTradingSnapshot snapshot, Long tenantId, Long ownerId)
            throws Exception {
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
            tradeMapper.insert(PaperTradingTrade.builder()
                    .accountId(snapshot.getAccountId())
                    .tradeIndex(i)
                    .timestampMs(trade.getTimestamp())
                    .type(trade.getType())
                    .price(trade.getPrice())
                    .quantity(trade.getQuantity())
                    .profit(trade.getProfit())
                    .signal(trade.getSignal())
                    .createdAt(now)
                    .build());
        }
    }
}
