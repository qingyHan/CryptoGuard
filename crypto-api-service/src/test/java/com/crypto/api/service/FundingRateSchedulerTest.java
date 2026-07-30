package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class FundingRateSchedulerTest {

    @Test
    void 默认关闭时不应采集() {
        FundingRateHistoryService historyService = mock(FundingRateHistoryService.class);
        FundingRateScheduler scheduler = new FundingRateScheduler(
                new FundingRateProperties(), historyService, mock(ScheduledJobCoordinator.class),
                new SimpleMeterRegistry());

        scheduler.collectInternal();

        verify(historyService, never()).collect(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void 启用时应按去重后的配置标的逐一采集() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setEnabled(true);
        properties.setSymbols(List.of("BTC-USDT", "BTC-USDT", "ETH-USDT"));
        FundingRateHistoryService historyService = mock(FundingRateHistoryService.class);
        FundingRateScheduler scheduler = new FundingRateScheduler(
                properties, historyService, mock(ScheduledJobCoordinator.class), new SimpleMeterRegistry());

        scheduler.collectInternal();

        verify(historyService).collect("BTC-USDT");
        verify(historyService).collect("ETH-USDT");
    }
}
