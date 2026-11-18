package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.BacktestResult;
import com.crypto.common.utils.DateTimeUtil;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * Paper trading thin layer over {@link BacktestTradingEngine}.
 *
 * <p>The wrapper owns session metadata only; all fills, fees, slippage and
 * performance metrics go through the backtest engine/calculator to avoid a
 * second matching implementation.</p>
 */
public class PaperTradingEngine {

    private static final String STATUS_RUNNING = "RUNNING";

    private final String accountId;
    private final String symbol;
    private final String strategyType;
    private final BacktestParams params;
    private final BacktestTradingEngine tradingEngine;
    private String feedMode;
    private String interval;
    private String signal;
    private String signalSource;
    private String dataSource;
    private Long dataFreshnessMs;

    private PaperTradingEngine(String accountId, String symbol, String strategyType,
            BacktestParams params, BacktestTradingEngine tradingEngine) {
        this.accountId = accountId;
        this.symbol = symbol;
        this.strategyType = normalizeStrategy(strategyType);
        this.params = params;
        this.tradingEngine = tradingEngine;
    }

    public static PaperTradingEngine start(String accountId, String symbol,
            String strategyType, BacktestParams params) {
        String normalized = normalizeStrategy(strategyType);
        return new PaperTradingEngine(accountId, symbol, normalized, params,
                new BacktestTradingEngine(strategyName(normalized), params));
    }

    /** 最近一次被采纳的 Bar 的喂数元数据，随账户持久化，恢复引擎时带回（FR-41）。 */
    public record FeedState(String feedMode, String interval, String signal, String signalSource,
            String dataSource, Long dataFreshnessMs) {
        public static final FeedState NONE = new FeedState(null, null, null, null, null, null);
    }

    public static PaperTradingEngine restore(String accountId, String symbol,
            String strategyType, BacktestParams params, BacktestTradingEngine.State state) {
        return restore(accountId, symbol, strategyType, params, state, FeedState.NONE);
    }

    public static PaperTradingEngine restore(String accountId, String symbol, String strategyType,
            BacktestParams params, BacktestTradingEngine.State state, FeedState feed) {
        String normalized = normalizeStrategy(strategyType);
        PaperTradingEngine engine = new PaperTradingEngine(accountId, symbol, normalized, params,
                BacktestTradingEngine.restore(strategyName(normalized), params, state));
        engine.feedMode = feed.feedMode();
        engine.interval = feed.interval();
        engine.signal = feed.signal();
        engine.signalSource = feed.signalSource();
        engine.dataSource = feed.dataSource();
        engine.dataFreshnessMs = feed.dataFreshnessMs();
        return engine;
    }

    /** 喂一根 Bar；应答说明是否被采纳（FR-22：此前重复或更早的 Bar 被静默忽略）。 */
    public PaperTradingSnapshot onBar(PaperTradingBarRequest bar) {
        // 请求体已按 @Positive 校验；内部喂数路径（实时、调度）不经过校验，这里再守一道
        if (bar.getOpen() == null || bar.getOpen().signum() <= 0
                || bar.getClose() == null || bar.getClose().signum() <= 0) {
            throw new IllegalArgumentException("paper trading bar prices must be positive");
        }
        String rejectReason = rejectReason(bar.getTimestamp());
        if (rejectReason != null) {
            PaperTradingSnapshot ignored = snapshot();
            ignored.setAccepted(false);
            ignored.setRejectReason(rejectReason);
            return ignored;
        }
        String signal = normalizeSignal(bar.getSignal());
        String label = (bar.getSignalLabel() == null || bar.getSignalLabel().isBlank())
                ? signal
                : bar.getSignalLabel();
        applyFeedMetadata(bar, signal);
        tradingEngine.onBar(bar.getTimestamp(), bar.getOpen(), bar.getClose(), signal, label);
        PaperTradingSnapshot taken = snapshot();
        taken.setAccepted(true);
        return taken;
    }

    public PaperTradingSnapshot close(BigDecimal lastPrice) {
        tradingEngine.closePosition(lastPrice);
        return snapshot();
    }

    public PaperTradingSnapshot snapshot() {
        BacktestResult result = tradingEngine.getResult();
        BacktestMetricsCalculator.apply(result, tradingEngine.getInitialCash(), tradingEngine.getMarkedEquity(),
                tradingEngine.getTotalFees(), tradingEngine.getTotalSlippage());
        return PaperTradingSnapshot.builder()
                .accountId(accountId)
                .symbol(symbol)
                .strategyType(strategyType)
                .status(STATUS_RUNNING)
                .advisoryOnly(true)
                .initialCash(params.getInitialCash())
                .result(result)
                .feedMode(feedMode)
                .interval(resolveSnapshotInterval())
                .lastBarTimestamp(lastProcessedBarTimestamp())
                .signal(signal)
                .signalSource(signalSource)
                .dataSource(dataSource)
                .dataFreshnessMs(dataFreshnessMs)
                .engineState(tradingEngine.snapshotState())
                .params(params)
                .feeRate(params.getFeeRate())
                .slippageBps(params.getSlippageBps())
                .positionSize(params.getPositionSize())
                .updatedAt(DateTimeUtil.nowUtcInstant().toEpochMilli())
                .build();
    }

    public BacktestTradingEngine.State snapshotState() {
        return tradingEngine.snapshotState();
    }

    public BacktestParams getParams() {
        return params;
    }

    public String getSymbol() {
        return symbol;
    }

    public String getStrategyType() {
        return strategyType;
    }

    private String rejectReason(Long timestamp) {
        if (timestamp == null) {
            return null;
        }
        Long last = lastProcessedBarTimestamp();
        if (last == null) {
            return null;
        }
        if (timestamp.equals(last)) {
            return "DUPLICATE";
        }
        return timestamp < last ? "STALE" : null;
    }

    private void applyFeedMetadata(PaperTradingBarRequest bar, String signal) {
        this.feedMode = normalizeBlank(bar.getFeedMode(), "MANUAL_DEBUG");
        this.interval = normalizeInterval(bar.getInterval(), params.getInterval());
        this.signal = signal;
        this.signalSource = normalizeBlank(bar.getSignalSource(),
                "MANUAL_DEBUG".equals(feedMode) ? "MANUAL" : "SYSTEM");
        this.dataSource = normalizeBlank(bar.getDataSource(),
                "MANUAL_DEBUG".equals(feedMode) ? "MANUAL" : "UNKNOWN");
        this.dataFreshnessMs = bar.getDataFreshnessMs();
        if ((bar.getSignalLabel() == null || bar.getSignalLabel().isBlank()) && signal != null) {
            this.signalSource = normalizeBlank(this.signalSource, "SYSTEM");
        }
    }

    private String resolveSnapshotInterval() {
        return normalizeInterval(interval, params.getInterval());
    }

    private Long lastProcessedBarTimestamp() {
        BacktestResult result = tradingEngine.getResult();
        if (result == null || result.getEquityCurve() == null || result.getEquityCurve().isEmpty()) {
            return null;
        }
        return result.getEquityCurve().get(result.getEquityCurve().size() - 1).getTimestamp();
    }

    private static String normalizeBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeInterval(String value, String fallback) {
        String resolved = value == null || value.isBlank() ? fallback : value;
        return resolved == null || resolved.isBlank() ? null : resolved.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeSignal(String signal) {
        if (signal == null || signal.isBlank()) {
            return "HOLD";
        }
        String normalized = signal.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "BUY", "SELL", "HOLD" -> normalized;
            default -> "HOLD";
        };
    }

    private static String normalizeStrategy(String strategyType) {
        return (strategyType == null || strategyType.isBlank())
                ? "MANUAL"
                : strategyType.trim().toUpperCase(Locale.ROOT);
    }

    private static String strategyName(String strategyType) {
        return "Paper Trading - " + strategyType;
    }
}
