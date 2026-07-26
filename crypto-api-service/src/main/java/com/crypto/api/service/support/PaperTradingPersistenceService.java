package com.crypto.api.service.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.Trade;
import com.crypto.api.entity.PaperTradingPosition;
import com.crypto.api.entity.PaperTradingTrade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.PaperTradingPositionMapper;
import com.crypto.api.repository.PaperTradingTradeMapper;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class PaperTradingPersistenceService {

    private final PaperTradingPositionMapper positionMapper;
    private final PaperTradingTradeMapper tradeMapper;
    private final ObjectMapper objectMapper;

    public PaperTradingPersistenceService(PaperTradingPositionMapper positionMapper,
            PaperTradingTradeMapper tradeMapper,
            ObjectMapper objectMapper) {
        this.positionMapper = positionMapper;
        this.tradeMapper = tradeMapper;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void saveSnapshot(PaperTradingSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        try {
            PaperTradingPosition existing = selectAccessiblePosition(snapshot.getAccountId());
            int persistedTradeCount = existing == null || existing.getTradeCount() == null
                    ? 0
                    : Math.max(0, existing.getTradeCount());
            PaperTradingPosition entity = toPositionEntity(snapshot);
            if (existing == null) {
                positionMapper.insert(entity);
            } else {
                entity.setId(existing.getId());
                entity.setCreatedAt(existing.getCreatedAt());
                positionMapper.updateById(entity);
            }
            appendNewTrades(snapshot, persistedTradeCount);
        } catch (Exception ex) {
            log.warn("Save paper trading snapshot failed: accountId={}, reason={}",
                    snapshot.getAccountId(), ex.getClass().getSimpleName());
            throw ex instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new RuntimeException("save paper trading snapshot failed", ex);
        }
    }

    public PaperTradingEngine loadEngine(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        try {
            BacktestParams params = objectMapper.readValue(position.getParamsJson(), BacktestParams.class);
            BacktestTradingEngine.State state = objectMapper.readValue(
                    position.getEngineStateJson(), BacktestTradingEngine.State.class);
            return PaperTradingEngine.restore(position.getAccountId(), position.getSymbol(),
                    position.getStrategyType(), params, state);
        } catch (Exception ex) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "paper trading account state is invalid", ex);
        }
    }

    public PaperTradingSnapshot loadSnapshot(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        try {
            BacktestParams params = objectMapper.readValue(position.getParamsJson(), BacktestParams.class);
            BacktestTradingEngine.State state = objectMapper.readValue(
                    position.getEngineStateJson(), BacktestTradingEngine.State.class);
            BacktestResult result = position.getResultJson() == null || position.getResultJson().isBlank()
                    ? null
                    : objectMapper.readValue(position.getResultJson(), BacktestResult.class);
            return PaperTradingSnapshot.builder()
                    .accountId(position.getAccountId())
                    .symbol(position.getSymbol())
                    .strategyType(position.getStrategyType())
                    .status(position.getStatus())
                    .advisoryOnly(true)
                    .initialCash(position.getInitialCash())
                    .result(result)
                    .feedMode(position.getFeedMode())
                    .interval(position.getInterval() == null ? params.getInterval() : position.getInterval())
                    .lastBarTimestamp(position.getLastBarTimestamp())
                    .signal(position.getLastSignal())
                    .signalSource(position.getSignalSource())
                    .dataSource(position.getDataSource())
                    .dataFreshnessMs(position.getDataFreshnessMs())
                    .engineState(state)
                    .params(params)
                    .updatedAt(position.getUpdatedAt() == null
                            ? DateTimeUtil.nowUtcInstant().toEpochMilli()
                            : DateTimeUtil.utcDateTimeToInstant(position.getUpdatedAt()).toEpochMilli())
                    .build();
        } catch (Exception ex) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "paper trading account snapshot is invalid", ex);
        }
    }

    public List<Trade> listTrades(String accountId) {
        PaperTradingPosition position = selectAccessiblePosition(accountId);
        if (position == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found");
        }
        LambdaQueryWrapper<PaperTradingTrade> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingTrade::getAccountId, accountId)
                .orderByAsc(PaperTradingTrade::getTradeIndex);
        List<PaperTradingTrade> rows = tradeMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Trade> trades = new ArrayList<>();
        for (PaperTradingTrade row : rows) {
            trades.add(Trade.builder()
                    .timestamp(row.getTimestampMs() == null ? 0L : row.getTimestampMs())
                    .type(row.getType())
                    .price(row.getPrice())
                    .quantity(row.getQuantity())
                    .profit(row.getProfit())
                    .signal(row.getSignal())
                    .build());
        }
        return trades;
    }

    private PaperTradingPosition selectAccessiblePosition(String accountId) {
        LambdaQueryWrapper<PaperTradingPosition> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PaperTradingPosition::getAccountId, accountId)
                .eq(PaperTradingPosition::getTenantId, CurrentUserContext.tenantIdOrDefault());
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(PaperTradingPosition::getUserId).or().eq(PaperTradingPosition::getUserId, userId));
        }
        wrapper.last("LIMIT 1");
        return positionMapper.selectOne(wrapper);
    }

    private PaperTradingPosition toPositionEntity(PaperTradingSnapshot snapshot) throws Exception {
        BacktestResult result = snapshot.getResult();
        LocalDateTime now = DateTimeUtil.nowUtc();
        return PaperTradingPosition.builder()
                .accountId(snapshot.getAccountId())
                .tenantId(CurrentUserContext.tenantIdOrDefault())
                .userId(CurrentUserContext.userIdOrNull())
                .symbol(snapshot.getSymbol())
                .strategyType(snapshot.getStrategyType())
                .status(snapshot.getStatus())
                .initialCash(snapshot.getInitialCash())
                .tradeCount(result == null || result.getTrades() == null ? 0 : result.getTrades().size())
                .feedMode(snapshot.getFeedMode())
                .interval(snapshot.getInterval())
                .lastBarTimestamp(snapshot.getLastBarTimestamp())
                .lastSignal(snapshot.getSignal())
                .signalSource(snapshot.getSignalSource())
                .dataSource(snapshot.getDataSource())
                .dataFreshnessMs(snapshot.getDataFreshnessMs())
                .paramsJson(objectMapper.writeValueAsString(snapshot.getParams()))
                .engineStateJson(objectMapper.writeValueAsString(snapshot.getEngineState()))
                .resultJson(objectMapper.writeValueAsString(result))
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void appendNewTrades(PaperTradingSnapshot snapshot, int persistedTradeCount) {
        BacktestResult result = snapshot.getResult();
        if (result == null || result.getTrades() == null || result.getTrades().size() <= persistedTradeCount) {
            return;
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        for (int i = persistedTradeCount; i < result.getTrades().size(); i++) {
            Trade trade = result.getTrades().get(i);
            tradeMapper.insert(PaperTradingTrade.builder()
                    .accountId(snapshot.getAccountId())
                    .tradeIndex(i)
                    .timestampMs(trade.getTimestamp())
                    .type(trade.getType())
                    .price(trade.getPrice())
                    .quantity(trade.getQuantity())
                    .profit(trade.getProfit())
                    .signal(trade.getSignal())
                    .createdAt(now)
                    .build());
        }
    }
}
