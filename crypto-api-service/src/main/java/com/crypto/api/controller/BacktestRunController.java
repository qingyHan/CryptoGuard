package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.backtest.BacktestRunExecutor;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.PaperTradingSnapshot;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 回测运行接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@Slf4j
@RestController
@RequestMapping("/api/backtests")
public class BacktestRunController {

    /** runId 格式：32 位十六进制（UUID 去横线） */
    private static final Pattern RUN_ID_PATTERN =
            Pattern.compile("[a-f0-9]{32}");
    private final BacktestRunExecutor runExecutor;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunPersistenceService persistenceService;
    private final PaperTradingService paperTradingService;

    // ── Micrometer metrics ───────────────────────────────────────────────────
    /** End-to-end latency of a single backtest run (data-load + strategy execution). */
    private final Timer   backtestRunTimer;
    /** Counts how many backtest runs completed successfully. */
    private final Counter backtestRunSuccessCounter;
    /** Counts how many backtest runs failed with an exception. */
    private final Counter backtestRunFailureCounter;

    public BacktestRunController(BacktestRunExecutor runExecutor,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            PaperTradingService paperTradingService,
            MeterRegistry meterRegistry) {
        this.runExecutor          = runExecutor;
        this.backtestRunStore     = backtestRunStore;
        this.persistenceService   = persistenceService;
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
            Map<String, Object> payload = runExecutor.execute(params, BacktestRunExecutor.Progress.NONE);
            backtestRunSuccessCounter.increment();
            timerSample.stop(backtestRunTimer);
            return ApiResponse.success(payload);
        } catch (RuntimeException e) {
            backtestRunFailureCounter.increment();
            timerSample.stop(backtestRunTimer);
            log.error("create backtest run failed", e);
            throw e;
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

    /** 运行标签：只读，与运行同样的访问规则。 */
    @GetMapping("/runs/{runId}/tags")
    public ApiResponse<Map<String, Object>> getRunTags(@PathVariable String runId) {
        if (!RUN_ID_PATTERN.matcher(runId).matches()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid runId format");
        }
        if (!persistenceService.canAccessRun(runId)) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "run not found");
        }
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("runId", runId);
        data.put("tags", persistenceService.loadRunTags(runId));
        return ApiResponse.success(data);
    }

    @PostMapping("/runs/{runId}/paper-trading-account")
    public ApiResponse<PaperTradingSnapshot> createPaperTradingAccount(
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
