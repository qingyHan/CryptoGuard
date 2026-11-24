package com.crypto.api.service.backtest;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestTradingEngine;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.common.entity.KlineData;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/**
 * 一次回测从校验到入库的完整执行，同步接口 {@code POST /runs} 与回测任务（FR-13）共用。
 *
 * <p>阶段边界与策略逐根循环中检查线程中断，任务被取消时以 {@link CancellationException} 结束；
 * 已入库之前取消不会留下运行记录。数据载入（ClickHouse 查询）本身不响应中断，取消在载入结束后生效。</p>
 */
@Service
public class BacktestRunExecutor {

    private static final long MAX_BACKTEST_SPAN_MS = 31L * 24 * 60 * 60 * 1000;

    /** 执行进度回调；同步接口不关心进度。 */
    public interface Progress {
        Progress NONE = phase -> { };

        void enter(BacktestJob.Phase phase);
    }

    private final BacktestDataService backtestDataService;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunPersistenceService persistenceService;
    private final TradingStrategyRegistry strategyRegistry;

    public BacktestRunExecutor(BacktestDataService backtestDataService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            TradingStrategyRegistry strategyRegistry) {
        this.backtestDataService = backtestDataService;
        this.backtestRunStore = backtestRunStore;
        this.persistenceService = persistenceService;
        this.strategyRegistry = strategyRegistry;
    }

    /**
     * 校验不依赖数据的参数（必填项、时间范围、策略类型与策略参数）。提交任务时先调用，参数有误立即 400，
     * 不必排队后才失败；不补默认值（FR-12）。
     */
    public void validate(BacktestParams params) {
        if (params.getInitialCash() == null) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "initialCash is required");
        }
        if (params.getStrategyType() == null || params.getStrategyType().isBlank()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "strategyType is required");
        }
        // HTTP 单字段由 @Valid 校验；非 HTTP 的任务调用仍复核执行成本，跨字段约束在此处理。
        if (params.getStartTime() >= params.getEndTime()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid time range: start must be < end");
        }
        long spanMs;
        try {
            spanMs = Math.subtractExact(params.getEndTime(), params.getStartTime());
        } catch (ArithmeticException overflow) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "invalid time range: timestamp span overflow");
        }
        if (spanMs > MAX_BACKTEST_SPAN_MS) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "backtest time range cannot exceed 31 days");
        }
        String strategyType = params.getStrategyType().trim().toUpperCase(java.util.Locale.ROOT);
        params.setStrategyType(strategyType);
        if (!strategyRegistry.supports(strategyType)) {
            throw new BusinessException(
                    BizCode.BACKTEST_PARAM_INVALID,
                    "Unknown strategy type '" + strategyType + "'. Supported: "
                            + strategyRegistry.supportedTypes());
        }
        try {
            BacktestTradingEngine.validateSlippage(params.getSlippageBps());
            strategyRegistry.resolve(strategyType).validateParams(params);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, invalid.getMessage());
        }
    }

    /** 执行并入库，返回运行摘要（{@code runId} 等）。调用方须已在当前线程设置提交者的安全上下文。 */
    public Map<String, Object> execute(BacktestParams params, Progress progress) {
        return execute(params, progress, null);
    }

    /** 异步任务与同步运行共用计算路径，任务成功状态由持久化事务一并提交。 */
    public Map<String, Object> executeJob(BacktestParams params, Progress progress, String jobId) {
        return execute(params, progress, java.util.Objects.requireNonNull(jobId, "jobId"));
    }

    private Map<String, Object> execute(BacktestParams params, Progress progress, String jobId) {
        validate(params);
        progress.enter(BacktestJob.Phase.LOADING_DATA);
        BacktestDataMeta dataMeta = new BacktestDataMeta();
        List<KlineData> klines = backtestDataService.loadHistoricalKlines(params, dataMeta);
        if (klines.isEmpty()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "No historical data found for the specified period");
        }
        checkpoint();
        progress.enter(BacktestJob.Phase.RUNNING_STRATEGY);
        BacktestResult result = strategyRegistry.resolve(params.getStrategyType()).run(klines, params);
        checkpoint();

        progress.enter(BacktestJob.Phase.PERSISTING);
        String runId = UUID.randomUUID().toString().replace("-", "");
        if (jobId == null) {
            persistenceService.persistRun(runId, params, result, dataMeta);
        } else {
            persistenceService.persistJobRun(jobId, runId, params, result, dataMeta);
        }
        backtestRunStore.put(runId, result);

        Map<String, Object> payload = new HashMap<>();
        payload.put("runId", runId);
        payload.put("status", "COMPLETED");
        payload.put("totalReturn", result.getTotalReturn());
        payload.put("maxDrawdown", result.getMaxDrawdown());
        payload.put("sharpeRatio", result.getSharpeRatio());
        payload.put("sortinoRatio", result.getSortinoRatio());
        payload.put("calmarRatio", result.getCalmarRatio());
        payload.put("profitFactor", result.getProfitFactor());
        payload.put("finalCapital", result.getFinalCapital());
        payload.put("totalFees", result.getTotalFees());
        payload.put("totalSlippage", result.getTotalSlippage());
        payload.put("totalTrades", result.getTotalTrades());
        payload.put("engineMode", dataMeta.engineMode);
        payload.put("dataSource", dataMeta.dataSource);
        payload.put("dataVersion", dataMeta.dataVersion);
        return payload;
    }

    private static void checkpoint() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("backtest cancelled");
        }
    }
}
