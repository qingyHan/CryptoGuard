package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.MarketDataService;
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
import java.util.Map;
import java.util.Set;

/**
 * 行情实时接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@RestController
public class MarketRealtimeController {

    private final MarketDataService marketDataService;

    /** 逐源 dqScore 缺失时的兜底值，与 collector {@code FusionPriceEngine.DQ_FALLBACK_SCORE} 对齐。 */
    private static final BigDecimal DQ_FALLBACK_SCORE = new BigDecimal("0.70");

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
            if (fusedDetail.isEmpty() || toBigDecimal(fusedDetail.get("fusedPrice")) == null) {
                throw new BusinessException(BizCode.SYMBOL_NOT_FOUND, "price not found for symbol: " + symbol);
            }
            data.put("price", fusedDetail.get("fusedPrice"));
            data.put("quoteOrigin", fusedDetail.getOrDefault("quoteOrigin", MarketDataDTO.QuoteOrigin.UNKNOWN));
            data.put("changePercent", fusedDetail.get("changePercent"));
            data.put("timestamp", toUtcTimestampString(fusedDetail.get("timestamp")));
            Set<String> selectedSources = parseSources(sources);
            Map<String, Object> sourcePrices = filterSourceMap(fusedDetail.get("sourcePrices"), selectedSources);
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
            // FR-25：本次融合使用的剔除与偏离阈值；旧快照与 K 线降级没有时不给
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
        // K 线只有融合口径（N-14）：此前 source 被忽略、okx 等还原样回显，读者以为拿到的是单所 K 线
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
        BigDecimal high = BigDecimal.ZERO;
        BigDecimal low = BigDecimal.ZERO;
        Object sourcePricesObj = fused.get("sourcePrices");
        Map<String, Object> selectedPrices = filterSourceMap(sourcePricesObj, selectedSources);
        if (sourcePricesObj instanceof Map<?, ?> sourcePrices && !sourcePrices.isEmpty()) {
            for (Object value : selectedPrices.values()) {
                BigDecimal price = toBigDecimal(value);
                if (price == null) {
                    continue;
                }
                if (high.compareTo(BigDecimal.ZERO) == 0 || price.compareTo(high) > 0) {
                    high = price;
                }
                if (low.compareTo(BigDecimal.ZERO) == 0 || price.compareTo(low) < 0) {
                    low = price;
                }
            }
        }
        BigDecimal spread = high.subtract(low);
        BigDecimal spreadPct = BigDecimal.ZERO;
        if (low.compareTo(BigDecimal.ZERO) > 0) {
            spreadPct = spread.divide(low, 8, java.math.RoundingMode.HALF_UP)
                    .multiply(new BigDecimal("100"));
        }
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", normalizeResponseSymbol(String.valueOf(fused.get("stdSymbol")), symbol));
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

    /**
     * 按所选源重算置信度：{@code confidence = avgDq(已连通的所选源) × coverage}，
     * 其中 {@code coverage = 已连通所选源数 / 所选源数}。口径与 collector 的
     * {@code FusionPriceEngine}（{@code avgDq × coverage}）一致，从而保证：
     * <ul>
     *   <li>选中全部源且全部连通时，重算值等于全局置信度；</li>
     *   <li>选中较少源或部分源失联时，置信度随之下降，真实反映数据质量。</li>
     * </ul>
     * 逐源 dqScore 缺失（如 collector 尚未升级）时按 {@link #DQ_FALLBACK_SCORE} 兜底，避免误判为 0。
     */
    private BigDecimal recomputeConfidence(Set<String> selectedSources, Map<String, Object> sourcePrices,
            Map<String, Object> sourceDq) {
        if (selectedSources.isEmpty()) {
            return BigDecimal.ZERO;
        }
        List<String> connected = selectedSources.stream()
                .filter(source -> toBigDecimal(sourcePrices.get(source)) != null)
                .toList();
        if (connected.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal dqSum = BigDecimal.ZERO;
        for (String source : connected) {
            BigDecimal dq = toBigDecimal(sourceDq.get(source));
            dqSum = dqSum.add(dq == null ? DQ_FALLBACK_SCORE : dq);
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
        String normalized = source.trim().toLowerCase();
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
