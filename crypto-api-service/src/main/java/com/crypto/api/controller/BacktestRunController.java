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
import com.crypto.api.service.PaperTradingService;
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
 * 回测运行接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@Slf4j
@RestController
@RequestMapping("/api/backtests")
public class BacktestRunController {

    private static final long MAX_BACKTEST_SPAN_MS = 31L * 24 * 60 * 60 * 1000;

    /** runId 格式：32 位十六进制（UUID 去横线） */
    private static final java.util.regex.Pattern RUN_ID_PATTERN =
            java.util.regex.Pattern.compile("[a-f0-9]{32}");
    private final BacktestService backtestService;
    private final BacktestDataService backtestDataService;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunPersistenceService persistenceService;
    private final TradingStrategyRegistry strategyRegistry;
    private final PaperTradingService paperTradingService;

    // ── Micrometer metrics ───────────────────────────────────────────────────
    /** End-to-end latency of a single backtest run (data-load + strategy execution). */
    private final Timer   backtestRunTimer;
    /** Counts how many backtest runs completed successfully. */
    private final Counter backtestRunSuccessCounter;
    /** Counts how many backtest runs failed with an exception. */
    private final Counter backtestRunFailureCounter;

    public BacktestRunController(BacktestService backtestService,
            BacktestDataService backtestDataService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            TradingStrategyRegistry strategyRegistry,
            PaperTradingService paperTradingService,
            MeterRegistry meterRegistry) {
        this.backtestService      = backtestService;
        this.backtestDataService  = backtestDataService;
        this.backtestRunStore     = backtestRunStore;
        this.persistenceService   = persistenceService;
        this.strategyRegistry     = strategyRegistry;
        this.paperTradingService  = paperTradingService;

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
            // 单字段校验交给 BacktestParams 上的 jakarta.validation 注解 + @Valid 处理；
            // 这里只保留跨字段约束（start < end），避免与 DTO 声明重复。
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
            if (!strategyRegistry.supports(strategyType)) {
                throw new BusinessException(
                        BizCode.BACKTEST_PARAM_INVALID,
                        "Unknown strategy type '" + strategyType + "'. Supported: "
                                + strategyRegistry.supportedTypes());
            }
            BacktestResult result;
            result = strategyRegistry.resolve(strategyType).run(klines, params);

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
            log.error("create backtest run failed", e);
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

    @PostMapping("/runs/{runId}/paper-trading-account")
    public ApiResponse<com.crypto.api.service.support.PaperTradingSnapshot> createPaperTradingAccount(
            @PathVariable String runId) {
        if (!RUN_ID_PATTERN.matcher(runId).matches()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid runId format");
        }
        return ApiResponse.success(paperTradingService.startFromBacktestRun(runId));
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
