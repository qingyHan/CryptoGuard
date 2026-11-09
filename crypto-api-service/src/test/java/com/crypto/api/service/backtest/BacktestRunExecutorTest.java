package com.crypto.api.service.backtest;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.strategy.StrategyLatestSignalParityTest;
import com.crypto.api.service.support.BacktestDataService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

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
}
