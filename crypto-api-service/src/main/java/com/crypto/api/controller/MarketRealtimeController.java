package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.MarketDataService;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 行情实时接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@RestController
public class MarketRealtimeController {

    private final MarketDataService marketDataService;

    public MarketRealtimeController(MarketDataService marketDataService) {
        this.marketDataService = marketDataService;
    }

    @GetMapping("/api/market/price")
    public ApiResponse<Map<String, Object>> getPrice(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "fused") String source,
            @RequestParam(required = false) String sources) {
        String normalizedSource = normalizeSource(source);
        Map<String, Object> data = new HashMap<>();
        data.put("source", normalizedSource);
        if ("fused".equals(normalizedSource)) {
            // 价格、来源明细与时间必须来自同一次缓存快照，不能拼接两次读取。
            Map<String, Object> fusedDetail = marketDataService.getFusedTicker(symbol);
            BigDecimal quotedPrice = toBigDecimal(fusedDetail.get("fusedPrice"));
            boolean withdrawn = QuoteAvailability.fromWire(fusedDetail.get("availability")) == QuoteAvailability.UNAVAILABLE
                    && fusedDetail.get("generatedAt") instanceof Number;
            if (fusedDetail.isEmpty() || (quotedPrice == null || quotedPrice.signum() <= 0) && !withdrawn) {
                throw new BusinessException(BizCode.SYMBOL_NOT_FOUND, "price not found for symbol: " + symbol);
            }
            data.put("availability", fusedDetail.getOrDefault("availability", QuoteAvailability.UNAVAILABLE));
            data.put("validUntil", fusedDetail.get("validUntil"));
            data.put("generatedAt", fusedDetail.get("generatedAt"));
            data.put("price", fusedDetail.get("fusedPrice"));
            data.put("quoteOrigin", fusedDetail.getOrDefault("quoteOrigin", MarketDataDTO.QuoteOrigin.UNKNOWN));
            data.put("changePercent", fusedDetail.get("changePercent"));
            data.put("timestamp", toUtcTimestampString(fusedDetail.get("timestamp")));
            Set<String> selectedSources = parseSources(sources);
            Map<String, Object> sourcePrices = filterSourcePrices(fusedDetail.get("sourcePrices"), selectedSources);
            Map<String, Object> sourceWeights = filterSourceMap(fusedDetail.get("sourceWeights"), selectedSources);
            Map<String, Object> sourceDq = filterSourceMap(fusedDetail.get("sourceDq"), selectedSources);
            data.put("symbol", normalizeResponseSymbol(String.valueOf(fusedDetail.get("stdSymbol")), symbol));
            data.put("sourcePrices", sourcePrices);
            data.put("sourceWeights", sourceWeights);
            data.put("sourceTrust", filterSourceMap(fusedDetail.get("sourceTrust"), selectedSources));
            data.put("sourceRollingTrust", filterSourceMap(fusedDetail.get("sourceRollingTrust"), selectedSources));
            data.put("sourceEventTimes", filterSourceMap(fusedDetail.get("sourceEventTimes"), selectedSources));
            // 显式选择来源时按 avgDq × coverage 评估置信度；融合价仍是系统全局口径。
            boolean explicitSelection = sources != null && !sources.isBlank();
            boolean unknownQuality = fusedDetail.get("confidence") == null && sourcePrices.isEmpty();
            data.put("confidence", explicitSelection && !unknownQuality
                    ? recomputeConfidence(selectedSources, sourcePrices, sourceDq)
                    : fusedDetail.get("confidence"));
            enrichSourceSelection(data, selectedSources, sourcePrices);
            // 本次融合使用的剔除与偏离阈值；旧快照与 K 线降级没有时不给
            if (fusedDetail.get("thresholds") != null) {
                data.put("thresholds", fusedDetail.get("thresholds"));
            }
        } else {
            MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice(symbol, normalizedSource);
            if (priceData == null) {
                throw new BusinessException(BizCode.SYMBOL_NOT_FOUND, "price not found for symbol: " + symbol);
            }
            data.put("symbol", normalizeResponseSymbol(priceData.getSymbol(), symbol));
            data.put("price", priceData.getPrice());
            data.put("quoteOrigin", priceData.getQuoteOrigin());
            data.put("availability", priceData.getAvailability());
            data.put("validUntil", priceData.getValidUntil());
            data.put("generatedAt", priceData.getGeneratedAt());
            data.put("changePercent", priceData.getChangePercent());
            data.put("timestamp", toUtcTimestampString(priceData.getUpdateTime()));
        }
        return ApiResponse.success(data);
    }

    @GetMapping("/api/market/list")
    public ApiResponse<List<MarketDataDTO>> list() {
        return ApiResponse.success(marketDataService.getMarketDataList());
    }

    // 注：/api/market/overview 由 MarketDataController#getMarketOverview() 提供（行为一致）。

    @GetMapping("/api/market/kline")
    public ApiResponse<Map<String, Object>> getKline(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "1m") String interval,
            @RequestParam(defaultValue = "fused") String source,
            @RequestParam(defaultValue = "100") Integer limit) {
        // K 线只有融合口径：此前 source 被忽略、okx 等还原样回显，读者以为拿到的是单所 K 线
        if (!"fused".equalsIgnoreCase(source.trim())) {
            throw BusinessException.badRequest("kline source must be fused: only fused klines are stored");
        }
        String normalizedSource = "fused";
        MarketDataDTO.KlineQueryRequest request = MarketDataDTO.KlineQueryRequest.builder()
                .symbol(symbol)
                .interval(interval)
                .limit(limit)
                .build();
        MarketDataDTO.KlineResponse response = marketDataService.getKlineData(request);
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", response.getSymbol());
        data.put("interval", response.getInterval());
        data.put("source", normalizedSource);
        data.put("count", response.getCount());
        data.put("data", response.getData());
        return ApiResponse.success(data);
    }

    @GetMapping("/api/market/spread")
    public ApiResponse<Map<String, Object>> getSpread(
            @RequestParam String symbol,
            @RequestParam(required = false) String sources) {
        Map<String, Object> fused = marketDataService.getFusedTicker(symbol);
        if (fused.isEmpty()) {
            throw new BusinessException(BizCode.SYMBOL_NOT_FOUND,
                    "market data not found for symbol: " + symbol);
        }
        Set<String> selectedSources = parseSources(sources);
        Map<String, Object> selectedPrices = filterSourcePrices(fused.get("sourcePrices"), selectedSources);
        List<BigDecimal> prices = selectedPrices.values().stream().map(this::toBigDecimal).toList();
        BigDecimal high = prices.stream().max(BigDecimal::compareTo).orElse(null);
        BigDecimal low = prices.stream().min(BigDecimal::compareTo).orElse(null);
        // 至少两个有正报价的来源才能比较；两个相同报价的真实零价差仍须保留。
        BigDecimal spread = prices.size() >= 2 ? high.subtract(low) : null;
        BigDecimal spreadPct = spread == null ? null
                : spread.divide(low, 8, java.math.RoundingMode.HALF_UP).multiply(new BigDecimal("100"));
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", normalizeResponseSymbol(String.valueOf(fused.get("stdSymbol")), symbol));
        data.put("availability", fused.getOrDefault("availability", QuoteAvailability.UNAVAILABLE));
        data.put("validUntil", fused.get("validUntil"));
        data.put("generatedAt", fused.get("generatedAt"));
        data.put("quoteOrigin", fused.getOrDefault("quoteOrigin", MarketDataDTO.QuoteOrigin.UNKNOWN));
        data.put("highSourcePrice", high);
        data.put("lowSourcePrice", low);
        data.put("spread", spread);
        data.put("spreadPercent", spreadPct);
        data.put("sourcePrices", selectedPrices);
        data.put("timestamp", toUtcTimestampString(fused.get("timestamp")));
        enrichSourceSelection(data, selectedSources, selectedPrices);
        return ApiResponse.success(data);
    }

    private Set<String> parseSources(String sources) {
        Set<String> selected = new LinkedHashSet<>();
        if (sources == null || sources.isBlank()) {
            selected.add("okx");
            selected.add("binance");
            selected.add("bybit");
            return selected;
        }
        for (String part : sources.split(",")) {
            String normalized = normalizeSource(part);
            if (!"fused".equals(normalized)) {
                selected.add(normalized);
            }
        }
        if (selected.isEmpty()) {
            selected.add("okx");
            selected.add("binance");
            selected.add("bybit");
        }
        return selected;
    }

    private Map<String, Object> filterSourceMap(Object raw, Set<String> selectedSources) {
        Map<String, Object> filtered = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (String source : selectedSources) {
                Object value = map.get(source);
                if (value != null) {
                    filtered.put(source, value);
                }
            }
        }
        return filtered;
    }

    private Map<String, Object> filterSourcePrices(Object raw, Set<String> selectedSources) {
        Map<String, Object> prices = filterSourceMap(raw, selectedSources);
        prices.entrySet().removeIf(entry -> {
            BigDecimal price = toBigDecimal(entry.getValue());
            return price == null || price.signum() <= 0;
        });
        return prices;
    }

    /** 所选来源有报价且质量均已知时计算 avgDq × 报价覆盖率；心跳连通性由独立接口描述。 */
    private BigDecimal recomputeConfidence(Set<String> selectedSources, Map<String, Object> sourcePrices,
            Map<String, Object> sourceDq) {
        if (selectedSources.isEmpty()) {
            return null;
        }
        List<String> connected = selectedSources.stream()
                .filter(source -> toBigDecimal(sourcePrices.get(source)) != null)
                .toList();
        if (connected.isEmpty()) {
            return null;
        }
        BigDecimal dqSum = BigDecimal.ZERO;
        for (String source : connected) {
            BigDecimal dq = toBigDecimal(sourceDq.get(source));
            if (dq == null || dq.signum() < 0 || dq.compareTo(BigDecimal.ONE) > 0) return null;
            dqSum = dqSum.add(dq);
        }
        BigDecimal avgDq = dqSum.divide(new BigDecimal(connected.size()), 8, java.math.RoundingMode.HALF_UP);
        BigDecimal coverage = new BigDecimal(connected.size())
                .divide(new BigDecimal(selectedSources.size()), 8, java.math.RoundingMode.HALF_UP);
        return avgDq.multiply(coverage).setScale(4, java.math.RoundingMode.HALF_UP);
    }

    private void enrichSourceSelection(Map<String, Object> data, Set<String> selectedSources,
            Map<String, Object> sourcePrices) {
        List<String> connectedSources = sourcePrices.entrySet().stream()
                .filter(entry -> toBigDecimal(entry.getValue()) != null)
                .map(Map.Entry::getKey)
                .toList();
        List<String> missingSources = selectedSources.stream()
                .filter(source -> !sourcePrices.containsKey(source))
                .toList();
        double coverage = selectedSources.isEmpty()
                ? 0.0d
                : Math.round(((double) connectedSources.size() / selectedSources.size()) * 10000.0d) / 10000.0d;

        data.put("selectedSources", List.copyOf(selectedSources));
        data.put("connectedSources", connectedSources);
        data.put("missingSources", missingSources);
        data.put("selectedSourceCount", selectedSources.size());
        data.put("connectedSourceCount", connectedSources.size());
        data.put("sourceCoverage", coverage);
        data.put("qualityMode", "selectedSources");
    }

    private String normalizeResponseSymbol(String normalizedSymbol, String rawSymbol) {
        if (normalizedSymbol != null && !normalizedSymbol.isBlank() && !"null".equalsIgnoreCase(normalizedSymbol)) {
            return normalizedSymbol;
        }
        return SymbolUtils.normalizeSymbol(rawSymbol);
    }

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return "fused";
        }
        String normalized = source.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "fused", "okx", "binance", "bybit" -> normalized;
            default -> "fused";
        };
    }

    private BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    private String toUtcTimestampString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return DateTimeUtil.formatUtcInstant(instant);
        }
        if (value instanceof LocalDateTime localDateTime) {
            return DateTimeUtil.formatUtcInstant(localDateTime);
        }
        if (value instanceof CharSequence text) {
            LocalDateTime parsed = DateTimeUtil.parseUtcDateTimeFlexible(text.toString());
            return parsed == null ? text.toString() : DateTimeUtil.formatUtcInstant(parsed);
        }
        return String.valueOf(value);
    }
}
