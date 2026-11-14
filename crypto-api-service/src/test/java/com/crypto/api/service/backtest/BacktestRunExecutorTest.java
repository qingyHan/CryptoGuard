package com.crypto.api.service.backtest;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.strategy.StrategyLatestSignalParityTest;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("BacktestRunExecutor 校验（FR-12）")
class BacktestRunExecutorTest {

    private final BacktestDataService data = mock(BacktestDataService.class);
    private final BacktestRunExecutor executor = new BacktestRunExecutor(data, mock(BacktestRunStore.class),
            mock(BacktestRunPersistenceService.class), StrategyLatestSignalParityTest.registry());

    private static BacktestParams params() {
        BacktestParams params = StrategyLatestSignalParityTest.params("MACD");
        params.setStartTime(1_000L);
        params.setEndTime(61_000L);
        return params;
    }

    @Test
    @DisplayName("没有初始资金或策略类型时 400，不再悄悄取 10000 与 MACD")
    void missingInitialCashOrStrategyIsRejected() {
        BacktestParams noCash = params();
        noCash.setInitialCash(null);
        assertThatThrownBy(() -> executor.validate(noCash))
                .isInstanceOf(BusinessException.class).hasMessageContaining("initialCash");
        BacktestParams noStrategy = params();
        noStrategy.setStrategyType(null);
        assertThatThrownBy(() -> executor.validate(noStrategy))
                .isInstanceOf(BusinessException.class).hasMessageContaining("strategyType");
    }

    @Test
    @DisplayName("策略参数越界在载入数据之前就 400（任务提交即拒绝），原因里有参数名")
    void outOfRangeStrategyParameterIsRejectedBeforeLoadingData() {
        BacktestParams params = params();
        params.setStrategyParams(Map.of("fastPeriod", 500));

        assertThatThrownBy(() -> executor.execute(params, BacktestRunExecutor.Progress.NONE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("fastPeriod")
                .extracting(ex -> ((BusinessException) ex).getHttpStatus().value()).isEqualTo(400);
        verify(data, never()).loadHistoricalKlines(any(), any());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 10000, 20000, Integer.MAX_VALUE})
    void invalidSlippageIsRejectedBeforeAnyDataReadInTheSharedTaskAndRunExecutor(int bps) {
        var parameters = params();
        parameters.setSlippageBps(bps);
        assertThatThrownBy(() -> executor.execute(parameters, BacktestRunExecutor.Progress.NONE))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getHttpStatus().value()).isEqualTo(400))
                .hasMessageContaining("slippageBps");
        verifyNoInteractions(data);
    }

    @Test
    void asynchronousExecutionCommitsTheJobWithTheRunBeforePublishingTheCache() {
        var persistence = mock(BacktestRunPersistenceService.class);
        var cache = mock(BacktestRunStore.class);
        var runExecutor = new BacktestRunExecutor(data, cache, persistence, StrategyLatestSignalParityTest.registry());
        when(data.loadHistoricalKlines(any(), any())).thenAnswer(invocation -> {
            BacktestRunPersistenceService.BacktestDataMeta meta = invocation.getArgument(1);
            meta.dataVersion = "bars-v1-sha256:" + "a".repeat(64);
            return StrategyLatestSignalParityTest.series(200);
        });

        Map<String, Object> result = runExecutor.executeJob(params(), BacktestRunExecutor.Progress.NONE, "job-1");

        var order = org.mockito.Mockito.inOrder(persistence, cache);
        order.verify(persistence).persistJobRun(org.mockito.ArgumentMatchers.eq("job-1"),
                org.mockito.ArgumentMatchers.eq((String) result.get("runId")), any(), any(), any());
        order.verify(cache).put(org.mockito.ArgumentMatchers.eq((String) result.get("runId")), any());
        verify(persistence, never()).persistRun(any(), any(), any(), any());
        assertThat(result).containsEntry("dataVersion", "bars-v1-sha256:" + "a".repeat(64));
    }

    @Test
    void failedCommitDoesNotPublishAnInMemorySuccess() {
        var persistence = mock(BacktestRunPersistenceService.class);
        var cache = mock(BacktestRunStore.class);
        var runExecutor = new BacktestRunExecutor(data, cache, persistence, StrategyLatestSignalParityTest.registry());
        when(data.loadHistoricalKlines(any(), any())).thenReturn(StrategyLatestSignalParityTest.series(200));
        org.mockito.Mockito.doThrow(new IllegalStateException("commit failed"))
                .when(persistence).persistJobRun(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> runExecutor.executeJob(params(), BacktestRunExecutor.Progress.NONE, "job-1"))
                .isInstanceOf(IllegalStateException.class).hasMessage("commit failed");
        verifyNoInteractions(cache);
    }
}
