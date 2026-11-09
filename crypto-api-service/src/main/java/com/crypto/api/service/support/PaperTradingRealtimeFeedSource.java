package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.api.service.strategy.AbstractTradingStrategy;
import com.crypto.api.service.strategy.TradingStrategy;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

@Service
public class PaperTradingRealtimeFeedSource {

    private static final String DEFAULT_INTERVAL = "1m";
    private static final String MANUAL = "MANUAL";
    static final String SIGNAL_SOURCE_STRATEGY = "STRATEGY";
    /** 策略账户本 Bar 算不出信号（K 线不足或没有 K 线）：观望，并如实标注来源。 */
    static final String SIGNAL_SOURCE_STRATEGY_UNAVAILABLE = "STRATEGY_UNAVAILABLE";
    /**
     * 策略信号的 K 线窗口。EMA 类指标依赖窗口起点，500 根约为默认最长预热（MACD 34 根）的 15 倍，
     * 起点带来的偏差已收敛到可忽略；窗口与回测从同一起点开始时信号逐根相同（见 StrategyLatestSignalParityTest）。
     */
    static final int STRATEGY_WINDOW_BARS = 500;
    /** 行情查询单次上限（MarketDataServiceImpl.getKlineData）。 */
    private static final int MAX_KLINE_LIMIT = 1000;

    private final MarketDataQueryPort marketDataQueryPort;
    private final TradingStrategyRegistry strategyRegistry;

    public PaperTradingRealtimeFeedSource(MarketDataQueryPort marketDataQueryPort,
            TradingStrategyRegistry strategyRegistry) {
        this.marketDataQueryPort = marketDataQueryPort;
        this.strategyRegistry = strategyRegistry;
    }

    /** 模拟盘账户可用的策略：MANUAL（人工信号）与引擎能计算信号的注册策略。 */
    public boolean supportsStrategy(String strategyType) {
        return strategyType != null
                && (MANUAL.equalsIgnoreCase(strategyType.trim()) || strategyRegistry.supports(strategyType.trim()));
    }

    /**
     * 账户的下一根实时 Bar。MANUAL 账户沿用请求中的人工信号；策略账户的信号由账户策略在最近 K 线上计算
     * （FR-18），请求中的信号被忽略；算不出时观望并标为 {@code STRATEGY_UNAVAILABLE}。
     */
    public PaperTradingBarRequest latestBar(String symbol, String interval,
            PaperTradingRealtimeFeedRequest request, String strategyType, BacktestParams params) {
        String resolvedInterval = normalizeInterval(interval);
        boolean manual = strategyType == null || MANUAL.equalsIgnoreCase(strategyType.trim());
        PaperTradingBarRequest fromKline = manual
                ? latestKlineBar(symbol, resolvedInterval, request, strategyType)
                : latestStrategyKlineBar(symbol, resolvedInterval, strategyType, params);
        if (fromKline != null) {
            return fromKline;
        }
        PaperTradingBarRequest fromTicker = latestTickerBar(symbol, resolvedInterval, request, strategyType);
        if (fromTicker != null) {
            if (!manual) {
                applySignal(fromTicker, "HOLD", SIGNAL_SOURCE_STRATEGY_UNAVAILABLE,
                        "no kline for " + resolvedInterval + ", strategy signal not computed");
            }
            return fromTicker;
        }
        throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                "realtime paper trading feed has no market data for " + symbol);
    }

    private PaperTradingBarRequest latestKlineBar(String symbol, String interval,
            PaperTradingRealtimeFeedRequest request, String strategyType) {
        MarketDataDTO.KlineResponse response = marketDataQueryPort.getKlineData(MarketDataDTO.KlineQueryRequest.builder()
                .symbol(symbol)
                .interval(interval)
                .limit(1)
                .build());
        Optional<MarketDataDTO.KlineData> latest = response == null || response.getData() == null
                ? Optional.empty()
                : response.getData().stream()
                        .filter(kline -> kline != null && kline.getOpenTime() != null && kline.getClose() != null)
                        .max(Comparator.comparing(MarketDataDTO.KlineData::getOpenTime));
        if (latest.isEmpty()) {
            return null;
        }
        MarketDataDTO.KlineData kline = latest.get();
        BigDecimal close = toDecimal(kline.getClose());
        BigDecimal open = toDecimal(kline.getOpen());
        if (close == null) {
            return null;
        }
        return enrich(PaperTradingBarRequest.builder()
                .timestamp(kline.getOpenTime().toEpochMilli())
                .open(open == null ? close : open)
                .close(close)
                .dataSource("REALTIME_KLINE")
                .interval(interval)
                .build(), request, strategyType);
    }

    private PaperTradingBarRequest latestStrategyKlineBar(String symbol, String interval,
            String strategyType, BacktestParams params) {
        TradingStrategy strategy = strategyRegistry.supports(strategyType) ? strategyRegistry.resolve(strategyType) : null;
        int required = strategy == null ? 1 : strategy.requiredBars(params);
        List<KlineData> history = klineHistory(symbol, interval,
                Math.min(MAX_KLINE_LIMIT, Math.max(STRATEGY_WINDOW_BARS, required)));
        if (history.isEmpty()) {
            return null;
        }
        KlineData latest = history.get(history.size() - 1);
        PaperTradingBarRequest bar = PaperTradingBarRequest.builder()
                .timestamp(DateTimeUtil.utcDateTimeToInstant(latest.getOpenTime()).toEpochMilli())
                .open(latest.getOpen() == null ? latest.getClose() : latest.getOpen())
                .close(latest.getClose())
                .dataSource("REALTIME_KLINE")
                .interval(interval)
                .feedMode("REALTIME")
                .build();
        bar.setDataFreshnessMs(freshnessMs(bar.getTimestamp()));
        if (strategy == null) {
            applySignal(bar, "HOLD", SIGNAL_SOURCE_STRATEGY_UNAVAILABLE,
                    "strategy " + strategyType + " is not supported");
        } else if (history.size() < required) {
            applySignal(bar, "HOLD", SIGNAL_SOURCE_STRATEGY_UNAVAILABLE,
                    "need " + required + " bars, got " + history.size());
        } else {
            AbstractTradingStrategy.SignalResult signal = strategy.latestSignal(history, params);
            applySignal(bar, signal.signal(), SIGNAL_SOURCE_STRATEGY, signal.label());
        }
        return bar;
    }

    /** 最近 {@code limit} 根有收盘价的 K 线，按开盘时间升序。 */
    private List<KlineData> klineHistory(String symbol, String interval, int limit) {
        MarketDataDTO.KlineResponse response = marketDataQueryPort.getKlineData(MarketDataDTO.KlineQueryRequest.builder()
                .symbol(symbol)
                .interval(interval)
                .limit(limit)
                .build());
        if (response == null || response.getData() == null) {
            return List.of();
        }
        return response.getData().stream()
                .filter(Objects::nonNull)
                .filter(kline -> kline.getOpenTime() != null && kline.getClose() != null && !kline.getClose().isBlank())
                .sorted(Comparator.comparing(MarketDataDTO.KlineData::getOpenTime))
                .map(kline -> KlineData.builder()
                        .symbol(symbol)
                        .interval(interval)
                        .openTime(DateTimeUtil.timestampToUtcDateTime(kline.getOpenTime().toEpochMilli()))
                        .open(toDecimal(kline.getOpen()))
                        .high(toDecimal(kline.getHigh()))
                        .low(toDecimal(kline.getLow()))
                        .close(toDecimal(kline.getClose()))
                        .volume(toDecimal(kline.getVolume()))
                        .build())
                .toList();
    }

    private static void applySignal(PaperTradingBarRequest bar, String signal, String source, String label) {
        bar.setSignal(signal);
        bar.setSignalSource(source);
        bar.setSignalLabel(label);
    }

    private PaperTradingBarRequest latestTickerBar(String symbol, String interval,
            PaperTradingRealtimeFeedRequest request, String strategyType) {
        MarketDataDTO.PriceData priceData = marketDataQueryPort.getRealtimePrice(symbol, "fused");
        // 模拟盘的融合 tick 兜底必须来自真实融合快照，不能升级历史价或补造事件时间。
        if (priceData == null || priceData.getPrice() == null || priceData.getPrice().signum() <= 0
                || priceData.getQuoteOrigin() != MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT
                || priceData.getUpdateTime() == null
                || priceData.getUpdateTime().isAfter(DateTimeUtil.nowUtcInstant())) {
            return null;
        }
        Instant updateTime = priceData.getUpdateTime();
        return enrich(PaperTradingBarRequest.builder()
                .timestamp(updateTime.toEpochMilli())
                .open(priceData.getPrice())
                .close(priceData.getPrice())
                .dataSource("FUSED_TICKER")
                .interval(interval)
                .build(), request, strategyType);
    }

    private PaperTradingBarRequest enrich(PaperTradingBarRequest bar,
            PaperTradingRealtimeFeedRequest request, String strategyType) {
        String signal = normalizeSignal(request == null ? null : request.getSignal());
        String signalSource = normalizeSignalSource(
                request == null ? null : request.getSignalSource(),
                strategyType);
        String signalLabel = request == null ? null : request.getSignalLabel();
        if (signalLabel == null || signalLabel.isBlank()) {
            signalLabel = signalSource + " " + signal;
        }
        bar.setSignal(signal);
        bar.setSignalLabel(signalLabel);
        bar.setFeedMode("REALTIME");
        bar.setSignalSource(signalSource);
        bar.setDataFreshnessMs(freshnessMs(bar.getTimestamp()));
        return bar;
    }

    private long freshnessMs(Long timestamp) {
        if (timestamp == null) {
            return 0L;
        }
        return Math.max(0L, DateTimeUtil.nowUtcInstant().toEpochMilli() - timestamp);
    }

    private String normalizeInterval(String interval) {
        return interval == null || interval.isBlank()
                ? DEFAULT_INTERVAL
                : interval.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeSignal(String signal) {
        if (signal == null || signal.isBlank()) {
            return "HOLD";
        }
        String normalized = signal.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "BUY", "SELL", "HOLD" -> normalized;
            default -> "HOLD";
        };
    }

    private String normalizeSignalSource(String signalSource, String strategyType) {
        if (signalSource == null || signalSource.isBlank()) {
            return "SYSTEM";
        }
        String normalized = signalSource.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "MANUAL", "STRATEGY", "MODEL", "SYSTEM" -> normalized;
            default -> "SYSTEM";
        };
    }

    private BigDecimal toDecimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return new BigDecimal(value.trim());
    }
}
