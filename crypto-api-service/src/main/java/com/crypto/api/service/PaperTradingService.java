package com.crypto.api.service;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.dto.PaperTradingStartRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingRealtimeFeedSource;
import com.crypto.api.service.support.PaperTradingSnapshot;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
public class PaperTradingService {

    private final PaperTradingPersistenceService persistenceService;
    private final PaperTradingRealtimeFeedSource realtimeFeedSource;

    public PaperTradingService(PaperTradingPersistenceService persistenceService,
            PaperTradingRealtimeFeedSource realtimeFeedSource) {
        this.persistenceService = persistenceService;
        this.realtimeFeedSource = realtimeFeedSource;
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

    public PaperTradingSnapshot onBar(String accountId, PaperTradingBarRequest request) {
        PaperTradingEngine engine = persistenceService.loadEngine(accountId);
        PaperTradingSnapshot snapshot = engine.onBar(request);
        persistenceService.saveSnapshot(snapshot);
        return snapshot;
    }

    public PaperTradingSnapshot feedRealtime(String accountId, PaperTradingRealtimeFeedRequest request) {
        PaperTradingEngine engine = persistenceService.loadEngine(accountId);
        String interval = resolveInterval(request, engine);
        PaperTradingBarRequest bar = realtimeFeedSource.latestBar(
                engine.getSymbol(), interval, request, engine.getStrategyType());
        PaperTradingSnapshot snapshot = engine.onBar(bar);
        persistenceService.saveSnapshot(snapshot);
        return snapshot;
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

    private BacktestParams toParams(PaperTradingStartRequest request) {
        long now = DateTimeUtil.nowUtcInstant().toEpochMilli();
        BigDecimal initialCash = request.getInitialCash() == null
                ? BigDecimal.valueOf(10000)
                : request.getInitialCash();
        String strategyType = request.getStrategyType() == null || request.getStrategyType().isBlank()
                ? "MANUAL"
                : request.getStrategyType().trim().toUpperCase(java.util.Locale.ROOT);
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
