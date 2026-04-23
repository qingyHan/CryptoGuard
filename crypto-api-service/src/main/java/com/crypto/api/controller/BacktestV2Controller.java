package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.BacktestService;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 回测接口 v2
 */
@Slf4j
@RestController
@RequestMapping("/api/v2/backtests")
public class BacktestV2Controller {

    /** runId 格式：32 位十六进制（UUID 去横线） */
    private static final java.util.regex.Pattern RUN_ID_PATTERN =
            java.util.regex.Pattern.compile("[a-f0-9]{32}");
    private final BacktestService backtestService;
    private final BacktestDataService backtestDataService;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunPersistenceService persistenceService;
    private final TradingStrategyRegistry strategyRegistry;

    // ── Micrometer metrics ───────────────────────────────────────────────────
    /** End-to-end latency of a single backtest run (data-load + strategy execution). */
    private final Timer   backtestRunTimer;
    /** Counts how many backtest runs completed successfully. */
    private final Counter backtestRunSuccessCounter;
    /** Counts how many backtest runs failed with an exception. */
    private final Counter backtestRunFailureCounter;

    public BacktestV2Controller(BacktestService backtestService,
            BacktestDataService backtestDataService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            TradingStrategyRegistry strategyRegistry,
            MeterRegistry meterRegistry) {
        this.backtestService      = backtestService;
        this.backtestDataService  = backtestDataService;
        this.backtestRunStore     = backtestRunStore;
        this.persistenceService   = persistenceService;
        this.strategyRegistry     = strategyRegistry;

        this.backtestRunTimer = Timer.builder("backtest.run.duration")
                .description("End-to-end duration of one backtest POST /runs request")
                .publishPercentileHistogram()
                .register(meterRegistry);
        this.backtestRunSuccessCounter = Counter.builder("backtest.run.completed")
                .description("Number of backtest runs completed successfully")
                .register(meterRegistry);
        this.backtestRunFailureCounter = Counter.builder("backtest.run.failed")
                .description("Number of backtest runs that threw an exception")
                .register(meterRegistry);
    }

    @PostMapping("/runs")
    public ApiResponse<Map<String, Object>> createRun(@Valid @RequestBody BacktestParams params) {
        Timer.Sample timerSample = Timer.start();
        try {
            if (params == null) {
                throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "params is required");
            }
            if (params.getSymbol() == null || params.getSymbol().isBlank()) {
                throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "symbol is required");
            }
            if (params.getStartTime() <= 0 || params.getEndTime() <= 0
                    || params.getStartTime() >= params.getEndTime()) {
                throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid time range");
            }
            if (params.getInitialCash() == null) {
                params.setInitialCash(BigDecimal.valueOf(10000));
            }
            BacktestDataMeta dataMeta = new BacktestDataMeta();
            List<KlineData> klines = backtestDataService.loadHistoricalKlines(params, dataMeta);
            if (klines.isEmpty()) {
                throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                        "No historical data found for the specified period");
            }

            String strategyType = params.getStrategyType() == null ? "MACD" : params.getStrategyType().toUpperCase();
            params.setStrategyType(strategyType);
            BacktestResult result;
            if (strategyRegistry.supports(strategyType)) {
                result = strategyRegistry.resolve(strategyType).run(klines, params);
            } else {
                // fallback: legacy BacktestService dispatch for unsupported types
                String engineMode = dataMeta.engineMode;
                boolean tickMode = "TICK".equalsIgnoreCase(engineMode);
                result = tickMode
                        ? backtestService.runMACDBacktestEventDriven(klines, params)
                        : backtestService.runMACDBacktest(klines, params);
            }

            String runId = UUID.randomUUID().toString().replace("-", "");
            backtestRunStore.put(runId, result);
            persistenceService.persistRun(runId, params, result, dataMeta);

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
            backtestRunSuccessCounter.increment();
            timerSample.stop(backtestRunTimer);
            return ApiResponse.success(payload);
        } catch (Exception e) {
            backtestRunFailureCounter.increment();
            timerSample.stop(backtestRunTimer);
            log.error("create v2 backtest run failed", e);
            throw e instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new RuntimeException("回测执行失败，请检查参数后重试", e);
        }
    }

    @GetMapping("/runs/{runId}")
    public ApiResponse<BacktestResult> getRun(@PathVariable String runId) {
        if (!RUN_ID_PATTERN.matcher(runId).matches()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid runId format");
        }
        BacktestResult result = resolveAccessibleRun(runId);
        if (result == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "run not found");
        }
        return ApiResponse.success(result);
    }

    @GetMapping("/runs/{runId}/trades")
    public ApiResponse<List<Trade>> getRunTrades(@PathVariable String runId) {
        if (!RUN_ID_PATTERN.matcher(runId).matches()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid runId format");
        }
        BacktestResult result = resolveAccessibleRun(runId);
        if (result == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "run not found");
        }
        return ApiResponse.success(result.getTrades());
    }

    @GetMapping("/runs/{runId}/equity")
    public ApiResponse<List<EquityPoint>> getRunEquity(@PathVariable String runId) {
        if (!RUN_ID_PATTERN.matcher(runId).matches()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid runId format");
        }
        BacktestResult result = resolveAccessibleRun(runId);
        if (result == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "run not found");
        }
        return ApiResponse.success(result.getEquityCurve());
    }

    private BacktestResult resolveAccessibleRun(String runId) {
        if (!persistenceService.canAccessRun(runId)) {
            return null;
        }

        BacktestResult cached = backtestRunStore.get(runId);
        if (cached != null) {
            return cached;
        }

        BacktestResult persisted = persistenceService.loadPersistedResult(runId);
        if (persisted != null) {
            backtestRunStore.put(runId, persisted);
        }
        return persisted;
    }
}
