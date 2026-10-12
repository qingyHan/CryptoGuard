package com.crypto.api.service.support;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;

@Service
public class PaperTradingRealtimeFeedSource {

    private static final String DEFAULT_INTERVAL = "1m";

    private final MarketDataQueryPort marketDataQueryPort;

    public PaperTradingRealtimeFeedSource(MarketDataQueryPort marketDataQueryPort) {
        this.marketDataQueryPort = marketDataQueryPort;
    }

    public PaperTradingBarRequest latestBar(String symbol, String interval,
            PaperTradingRealtimeFeedRequest request, String strategyType) {
        String resolvedInterval = normalizeInterval(interval);
        PaperTradingBarRequest fromKline = latestKlineBar(symbol, resolvedInterval, request, strategyType);
        if (fromKline != null) {
            return fromKline;
        }
        PaperTradingBarRequest fromTicker = latestTickerBar(symbol, resolvedInterval, request, strategyType);
        if (fromTicker != null) {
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
