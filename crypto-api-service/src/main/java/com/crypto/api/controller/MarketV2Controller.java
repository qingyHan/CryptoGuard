package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.MarketDataService;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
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
 * 行情接口 v2
 */
@RestController
@RequestMapping("/api/v2/market")
public class MarketV2Controller {

    private final MarketDataService marketDataService;

    public MarketV2Controller(MarketDataService marketDataService) {
        this.marketDataService = marketDataService;
    }

    @GetMapping("/price")
    public ApiResponse<Map<String, Object>> getPrice(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "fused") String source,
            @RequestParam(required = false) String sources) {
        String normalizedSource = normalizeSource(source);
        MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice(symbol, source);
        if (priceData == null) {
            throw new BusinessException(BizCode.SYMBOL_NOT_FOUND, "price not found for symbol: " + symbol);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", normalizeResponseSymbol(priceData.getSymbol(), symbol));
        data.put("source", normalizedSource);
        data.put("price", priceData.getPrice());
        data.put("changePercent", priceData.getChangePercent());
        data.put("timestamp", toUtcTimestampString(priceData.getUpdateTime()));
        if ("fused".equals(normalizedSource)) {
            Map<String, Object> fusedDetail = marketDataService.getFusedTicker(symbol);
            if (!fusedDetail.isEmpty()) {
                Set<String> selectedSources = parseSources(sources);
                Map<String, Object> sourcePrices = filterSourceMap(fusedDetail.get("sourcePrices"), selectedSources);
                Map<String, Object> sourceWeights = filterSourceMap(fusedDetail.get("sourceWeights"), selectedSources);
                data.put("symbol", normalizeResponseSymbol(
                        String.valueOf(fusedDetail.getOrDefault("stdSymbol", priceData.getSymbol())),
                        symbol));
                data.put("sourcePrices", sourcePrices);
                data.put("sourceWeights", sourceWeights);
                data.put("confidence", fusedDetail.get("confidence"));
                enrichSourceSelection(data, selectedSources, sourcePrices);
            }
        }
        return ApiResponse.success(data);
    }

    @GetMapping("/list")
    public ApiResponse<List<MarketDataDTO>> list() {
        return ApiResponse.success(marketDataService.getMarketDataList());
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview() {
        return ApiResponse.success(marketDataService.getMarketOverview());
    }

    @GetMapping("/kline")
    public ApiResponse<Map<String, Object>> getKline(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "1m") String interval,
            @RequestParam(defaultValue = "fused") String source,
            @RequestParam(defaultValue = "100") Integer limit) {
        String normalizedSource = normalizeSource(source);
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

    @GetMapping("/spread")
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
            return DateTimeUtil.formatUtcInstant(DateTimeUtil.nowUtcInstant());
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
