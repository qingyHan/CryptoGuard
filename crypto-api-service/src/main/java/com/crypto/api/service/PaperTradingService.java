package com.crypto.api.service;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.dto.PaperTradingStartRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.PaperTradingAccountSummary;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingRealtimeFeedSource;
import com.crypto.api.service.support.PaperTradingSnapshot;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
public class PaperTradingService {

    private final PaperTradingPersistenceService persistenceService;
    private final PaperTradingRealtimeFeedSource realtimeFeedSource;
    private final BacktestRunPersistenceService backtestRunPersistenceService;

    public PaperTradingService(PaperTradingPersistenceService persistenceService,
            PaperTradingRealtimeFeedSource realtimeFeedSource,
            BacktestRunPersistenceService backtestRunPersistenceService) {
        this.persistenceService = persistenceService;
        this.realtimeFeedSource = realtimeFeedSource;
        this.backtestRunPersistenceService = backtestRunPersistenceService;
    }

    public PaperTradingSnapshot start(PaperTradingStartRequest request) {
        BacktestParams params = toParams(request);
        String accountId = UUID.randomUUID().toString().replace("-", "");
        PaperTradingEngine engine = PaperTradingEngine.start(
                accountId, params.getSymbol(), params.getStrategyType(), params);
        PaperTradingSnapshot snapshot = engine.snapshot();
        persistenceService.saveSnapshot(snapshot);
        return snapshot;
    }

    public PaperTradingSnapshot startFromBacktestRun(String runId) {
        PaperTradingSnapshot existing = persistenceService.findAccessibleSnapshotBySourceRun(runId);
        if (existing != null) {
            // 每个回测在每个归属下只建一个账户（唯一键）；它被删除后不能再交回，也不能再建
            if (PaperTradingPersistenceService.STATUS_DELETED.equals(existing.getStatus())) {
                throw new BusinessException(BizCode.RESOURCE_CONFLICT,
                        "the paper trading account created from this backtest run was deleted");
            }
            return existing;
        }
        BacktestRunPersistenceService.BacktestRunSource source =
                backtestRunPersistenceService.loadAccessibleSuccessfulSource(runId);
        if (source == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND,
                    "persisted backtest run not found or inaccessible");
        }
        PaperTradingSnapshot snapshot = startRealtimeAccountFromSource(source);
        try {
            persistenceService.saveSnapshot(snapshot);
            return snapshot;
        } catch (DataIntegrityViolationException ex) {
            PaperTradingSnapshot concurrentlyCreated = persistenceService.findAccessibleSnapshotBySourceRun(runId);
            if (concurrentlyCreated != null) {
                return concurrentlyCreated;
            }
            throw ex;
        }
    }

    private PaperTradingSnapshot startRealtimeAccountFromSource(
            BacktestRunPersistenceService.BacktestRunSource source) {
        BacktestParams params = copyRealtimeParams(source.params());
        String accountId = UUID.randomUUID().toString().replace("-", "");
        PaperTradingEngine engine = PaperTradingEngine.start(
                accountId, params.getSymbol(), params.getStrategyType(), params);
        PaperTradingSnapshot snapshot = engine.snapshot();
        snapshot.setFeedMode("REALTIME");
        snapshot.setSourceBacktestRunId(source.runId());
        snapshot.setSourceDataVersion(source.dataVersion());
        snapshot.setSourceCodeVersion(source.codeVersion());
        return snapshot;
    }

    @Transactional
    public PaperTradingSnapshot onBar(String accountId, PaperTradingBarRequest request) {
        PaperTradingEngine engine = persistenceService.loadEngineForUpdate(accountId);
        PaperTradingSnapshot snapshot = engine.onBar(request);
        persistenceService.saveSnapshot(snapshot);
        return snapshot;
    }

    @Transactional
    public PaperTradingSnapshot feedRealtime(String accountId, PaperTradingRealtimeFeedRequest request) {
        PaperTradingEngine engine = persistenceService.loadEngineForUpdate(accountId);
        String interval = resolveInterval(request, engine);
        PaperTradingBarRequest bar = realtimeFeedSource.latestBar(
                engine.getSymbol(), interval, request, engine.getStrategyType(), engine.getParams());
        PaperTradingSnapshot snapshot = engine.onBar(bar);
        persistenceService.saveSnapshot(snapshot);
        return snapshot;
    }

    public PageResult<PaperTradingAccountSummary> listAccounts(long current, long size) {
        return persistenceService.listAccessibleAccounts(current, size);
    }

    public PaperTradingSnapshot stop(String accountId) {
        return persistenceService.changeStatus(accountId, PaperTradingPersistenceService.STATUS_STOPPED);
    }

    public void delete(String accountId) {
        persistenceService.changeStatus(accountId, PaperTradingPersistenceService.STATUS_DELETED);
    }

    public PaperTradingSnapshot get(String accountId) {
        return persistenceService.loadSnapshot(accountId);
    }

    public BacktestResult performance(String accountId) {
        return get(accountId).getResult();
    }

    public List<Trade> trades(String accountId) {
        return persistenceService.listTrades(accountId);
    }

    /** FR-12：没有初始资金时拒绝，不以 10000 顶替。 */
    private static BigDecimal requireInitialCash(BigDecimal initialCash, String reason) {
        if (initialCash == null) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, reason);
        }
        return initialCash;
    }

    private BacktestParams copyRealtimeParams(BacktestParams source) {
        long now = DateTimeUtil.nowUtcInstant().toEpochMilli();
        return BacktestParams.builder()
                .symbol(source.getSymbol())
                .strategyType(source.getStrategyType())
                .interval(normalizeInterval(source.getInterval()))
                .startTime(now)
                .endTime(now)
                .initialCash(requireInitialCash(source.getInitialCash(), "the source backtest run has no initial cash"))
                .feeRate(source.getFeeRate())
                .slippageBps(source.getSlippageBps())
                .positionSize(source.getPositionSize())
                .strategyParams(source.getStrategyParams() == null ? java.util.Map.of() : java.util.Map.copyOf(source.getStrategyParams()))
                .build();
    }

    private BacktestParams toParams(PaperTradingStartRequest request) {
        long now = DateTimeUtil.nowUtcInstant().toEpochMilli();
        BigDecimal initialCash = requireInitialCash(request.getInitialCash(), "initialCash is required");
        String strategyType = request.getStrategyType() == null || request.getStrategyType().isBlank()
                ? "MANUAL"
                : request.getStrategyType().trim().toUpperCase(java.util.Locale.ROOT);
        // 只接受引擎能运行的策略：未知类型此前会被当作只有标签的账户，喂数永远观望
        if (!"MANUAL".equals(strategyType) && !realtimeFeedSource.supportsStrategy(strategyType)) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "unsupported paper trading strategy: " + strategyType);
        }
        return BacktestParams.builder()
                .symbol(request.getSymbol())
                .strategyType(strategyType)
                .interval(normalizeInterval(request.getInterval()))
                .startTime(now)
                .endTime(now)
                .initialCash(initialCash)
                .feeRate(request.getFeeRate())
                .slippageBps(request.getSlippageBps())
                .positionSize(request.getPositionSize())
                .build();
    }

    private String resolveInterval(PaperTradingRealtimeFeedRequest request, PaperTradingEngine engine) {
        String requested = request == null ? null : request.getInterval();
        if (requested != null && !requested.isBlank()) {
            return normalizeInterval(requested);
        }
        String accountInterval = engine.getParams() == null ? null : engine.getParams().getInterval();
        return normalizeInterval(accountInterval);
    }

    private String normalizeInterval(String interval) {
        return interval == null || interval.isBlank()
                ? "1m"
                : interval.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
