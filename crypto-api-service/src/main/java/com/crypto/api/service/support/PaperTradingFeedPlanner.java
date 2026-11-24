package com.crypto.api.service.support;

import com.crypto.api.config.PaperTradingFeedProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.api.service.strategy.TradingStrategy;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

import static com.crypto.api.service.support.PaperTradingFeedProgress.Reason;
import static com.crypto.api.service.support.PaperTradingFeedProgress.Status;
import static com.crypto.api.dto.MarketDataDTO.KlineQueryRequest.MAX_LIMIT;

/** 在账户写事务外构造连续、已收盘且只使用当根可见历史的输入。 */
@Service
public class PaperTradingFeedPlanner {
    private static final String MANUAL = "MANUAL";
    private final MarketDataQueryPort market;
    private final TradingStrategyRegistry strategies;
    private final PaperTradingFeedProperties properties;
    private final Clock clock;

    @Autowired
    public PaperTradingFeedPlanner(MarketDataQueryPort market, TradingStrategyRegistry strategies,
            PaperTradingFeedProperties properties) {
        this(market, strategies, properties, Clock.systemUTC());
    }

    PaperTradingFeedPlanner(MarketDataQueryPort market, TradingStrategyRegistry strategies,
            PaperTradingFeedProperties properties, Clock clock) {
        this.market = market;
        this.strategies = strategies;
        this.properties = properties;
        this.clock = clock;
    }

    public boolean supportsStrategy(String type) {
        return type != null && (MANUAL.equalsIgnoreCase(type.trim()) || strategies.supports(type.trim()));
    }

    public PaperTradingFeedPlan plan(PaperTradingSnapshot base, PaperTradingRealtimeFeedRequest request) {
        BacktestParams params = base.getParams();
        if (params == null) {
            throw new IllegalStateException("Persisted paper trading parameters are missing");
        }
        PaperTradingInterval interval = PaperTradingInterval.parse(params.getInterval());
        if (request != null && request.getInterval() != null && !request.getInterval().isBlank()
                && PaperTradingInterval.parse(request.getInterval()) != interval) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "realtime feed interval must match the account interval");
        }
        long now = clock.millis();
        long target = interval.latestClosedOpen(now);
        Long last = base.getLastBarTimestamp();
        Long next = last == null ? null : Math.addExact(last, interval.millis());
        var bars = new ArrayList<PaperTradingFeedPlan.Bar>();
        if (base.getInterval() != null && PaperTradingInterval.parse(base.getInterval()) != interval) {
            return result(base, bars, Status.GAP, Reason.ACCOUNT_INTERVAL_MISMATCH, now, target, next);
        }
        if (last != null && !interval.isAligned(last)) {
            return result(base, bars, Status.GAP, Reason.CURSOR_MISALIGNED, now, target, next);
        }
        if (last != null && last > target) {
            return result(base, bars, Status.GAP, Reason.CURSOR_AHEAD, now, target, next);
        }
        if (next != null && next > target) {
            return result(base, bars, Status.CURRENT, Reason.NO_NEW_BAR, now, target, next);
        }
        String type = base.getStrategyType();
        boolean manual = type != null && MANUAL.equalsIgnoreCase(type.trim());
        if (!supportsStrategy(type)) {
            return result(base, bars, Status.GAP, Reason.UNSUPPORTED_STRATEGY, now, target, next);
        }
        TradingStrategy strategy = manual ? null : strategies.resolve(type);
        int required = strategy == null ? 1 : strategy.requiredBars(params);
        int window = strategy == null ? 1 : Math.max(properties.getStrategyWindowBars(), required);
        int limit = next == null ? window : window + properties.getMaxBarsPerBatch() - 1;
        if (limit > MAX_LIMIT) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                    "paper trading strategy window and recovery batch exceed the market query limit");
        }
        long end = next == null ? target : Math.min(target,
                Math.addExact(next, Math.multiplyExact(properties.getMaxBarsPerBatch() - 1L, interval.millis())));
        Long start = next == null ? null : Math.subtractExact(next, Math.multiplyExact(window - 1L, interval.millis()));
        // 展示查询按源开盘时间截取，须覆盖末桶的全部分钟；规划仍只接纳闭合目标内的桶。
        long queryEnd = Math.subtractExact(Math.addExact(end, interval.millis()), 1L);
        var query = MarketDataDTO.KlineQueryRequest.builder().symbol(base.getSymbol()).interval(interval.value())
                .startTime(start == null ? null : DateTimeUtil.timestampToUtcDateTime(start))
                .endTime(DateTimeUtil.timestampToUtcDateTime(queryEnd)).limit(limit).build();
        NavigableMap<Long, KlineData> history = history(base.getSymbol(), interval, market.getKlineData(query), now, start, end);
        if (next == null) {
            // 首次实时推进从当前已收盘桶开始，不把创建账户之前的旧行情当成在线启动。
            if (!history.containsKey(target)) {
                return result(base, bars, Status.WAITING, Reason.NO_CLOSED_BAR, now, target, target);
            }
            next = target;
        }
        for (int count = 0; count < properties.getMaxBarsPerBatch() && next <= end; count++) {
            KlineData kline = history.get(next);
            if (kline == null) {
                return result(base, bars, next < target ? Status.GAP : Status.WAITING,
                        Reason.MISSING_BAR, now, target, next);
            }
            List<KlineData> visible = contiguousHistory(history, next, interval.millis(), window);
            if (visible.size() < required) {
                return result(base, bars, Status.GAP, Reason.INSUFFICIENT_HISTORY, now, target, next);
            }
            boolean recovery = last != null && next < target;
            PaperTradingBarRequest input = PaperTradingBarRequest.builder().timestamp(next)
                    .open(kline.getOpen()).close(kline.getClose()).interval(interval.value())
                    .dataSource("REALTIME_KLINE").feedMode("REALTIME")
                    .dataFreshnessMs(Math.max(0, now - next)).build();
            if (strategy == null) {
                String rawSignal = (!recovery && request != null) ? request.getSignal() : null;
                boolean instructed = rawSignal != null && !rawSignal.isBlank();
                String signal = instructed ? rawSignal.trim().toUpperCase(java.util.Locale.ROOT) : "HOLD";
                if (!List.of("BUY", "SELL", "HOLD").contains(signal)) {
                    throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "unsupported paper trading signal");
                }
                input.setSignal(signal);
                input.setSignalSource(instructed ? "MANUAL" : "SYSTEM");
                input.setSignalLabel(recovery ? "历史恢复：无离线人工指令" : input.getSignalSource() + " " + signal);
            } else {
                var signal = strategy.latestSignal(visible, params);
                input.setSignal(signal.signal());
                input.setSignalSource("STRATEGY");
                input.setSignalLabel(signal.label());
            }
            bars.add(new PaperTradingFeedPlan.Bar(input, recovery));
            next = Math.addExact(next, interval.millis());
        }
        return result(base, bars, next <= target ? Status.RECOVERING : Status.CURRENT, null, now, target, next);
    }

    private NavigableMap<Long, KlineData> history(String symbol, PaperTradingInterval interval,
            MarketDataDTO.KlineResponse response, long now, Long start, long end) {
        if (response == null || response.getData() == null) {
            throw new IllegalStateException("Market kline response is missing its data collection");
        }
        var rows = new TreeMap<Long, KlineData>();
        for (var row : response.getData()) {
            if (row == null || row.getOpenTime() == null) {
                throw new IllegalStateException("Market kline response contains an invalid timestamp");
            }
            long at = row.getOpenTime().toEpochMilli();
            if (at > end || (start != null && at < start) || Math.addExact(at, interval.millis()) > now) {
                continue;
            }
            if (!interval.isAligned(at)) {
                throw new IllegalStateException("Market kline timestamp does not match its interval");
            }
            KlineData kline = KlineData.builder().symbol(symbol).interval(interval.value())
                    .openTime(DateTimeUtil.timestampToUtcDateTime(at))
                    .closeTime(DateTimeUtil.timestampToUtcDateTime(Math.addExact(at, interval.millis())))
                    .open(decimal(row.getOpen())).high(decimal(row.getHigh())).low(decimal(row.getLow()))
                    .close(decimal(row.getClose())).volume(decimal(row.getVolume())).build();
            if (kline.getOpen() == null || kline.getOpen().signum() <= 0
                    || kline.getClose() == null || kline.getClose().signum() <= 0) {
                throw new IllegalStateException("Market kline execution prices are missing or nonpositive");
            }
            if (rows.putIfAbsent(at, kline) != null) {
                throw new IllegalStateException("Market kline response contains duplicate time buckets");
            }
        }
        return rows;
    }

    private static BigDecimal decimal(String value) {
        try {
            return value == null || value.isBlank() ? null : new BigDecimal(value.trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalStateException("Market kline response contains an invalid number", invalid);
        }
    }

    private static List<KlineData> contiguousHistory(NavigableMap<Long, KlineData> history, long at, long step, int window) {
        var rows = new java.util.LinkedList<KlineData>();
        for (int count = 0; count < window; count++) {
            KlineData row = history.get(at);
            if (row == null) break;
            rows.addFirst(row);
            at = Math.subtractExact(at, step);
        }
        return List.copyOf(rows);
    }

    private static PaperTradingFeedPlan result(PaperTradingSnapshot base, List<PaperTradingFeedPlan.Bar> bars,
            Status status, Reason reason, long now, long target, Long next) {
        var previous = base.getFeedProgress();
        var recovered = bars.stream().filter(PaperTradingFeedPlan.Bar::recovery).toList();
        long total = Math.addExact(previous == null ? 0L : previous.totalRecoveredBars(), recovered.size());
        Long recoveredAt = previous == null ? null : previous.lastRecoveryAt();
        Long recoveredFrom = previous == null ? null : previous.lastRecoveryFrom();
        Long recoveredTo = previous == null ? null : previous.lastRecoveryTo();
        if (!recovered.isEmpty()) {
            recoveredAt = now;
            recoveredFrom = recovered.get(0).input().getTimestamp();
            recoveredTo = recovered.get(recovered.size() - 1).input().getTimestamp();
        }
        return new PaperTradingFeedPlan(bars, new PaperTradingFeedProgress(status, reason, now, target, next,
                bars.size(), recovered.size(), total, recoveredAt, recoveredFrom, recoveredTo));
    }
}
