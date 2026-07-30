package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 默认关闭的资金费率历史采集调度器。 */
@Slf4j
@Service
public class FundingRateScheduler {

    static final String JOB_NAME = "funding-rate-history-collect";

    private final FundingRateProperties properties;
    private final FundingRateHistoryService historyService;
    private final ScheduledJobCoordinator coordinator;
    private final MeterRegistry meterRegistry;

    public FundingRateScheduler(
            FundingRateProperties properties,
            FundingRateHistoryService historyService,
            ScheduledJobCoordinator coordinator,
            MeterRegistry meterRegistry) {
        this.properties = properties;
        this.historyService = historyService;
        this.coordinator = coordinator;
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelayString = "${crypto.funding-history.poll-interval-ms:300000}")
    public void collect() {
        coordinator.run(JOB_NAME, this::collectInternal);
    }

    void collectInternal() {
        if (!properties.isEnabled() || properties.getSymbols() == null) {
            return;
        }
        properties.getSymbols().stream()
                .filter(symbol -> symbol != null && !symbol.isBlank())
                .distinct()
                .forEach(this::collectSymbol);
    }

    private void collectSymbol(String symbol) {
        try {
            boolean written = historyService.collect(symbol);
            meterRegistry.counter("funding.history.collect", "outcome", written ? "written" : "duplicate")
                    .increment();
        } catch (Exception ex) {
            meterRegistry.counter("funding.history.collect", "outcome", "failed").increment();
            log.warn("资金费率采集失败: symbol={}, type={}", symbol, ex.getClass().getSimpleName());
        }
    }
}
