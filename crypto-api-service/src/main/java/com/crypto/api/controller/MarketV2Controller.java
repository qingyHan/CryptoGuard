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
import java.util.List;
import java.util.Map;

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
            @RequestParam(defaultValue = "fused") String source) {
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
                data.put("symbol", normalizeResponseSymbol(
                        String.valueOf(fusedDetail.getOrDefault("stdSymbol", priceData.getSymbol())),
                        symbol));
                data.put("sourcePrices", fusedDetail.get("sourcePrices"));
                data.put("sourceWeights", fusedDetail.get("sourceWeights"));
                data.put("confidence", fusedDetail.get("confidence"));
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
    public ApiResponse<Map<String, Object>> getSpread(@RequestParam String symbol) {
        Map<String, Object> fused = marketDataService.getFusedTicker(symbol);
        if (fused.isEmpty()) {
            throw new BusinessException(BizCode.SYMBOL_NOT_FOUND,
                    "market data not found for symbol: " + symbol);
        }
        BigDecimal high = BigDecimal.ZERO;
        BigDecimal low = BigDecimal.ZERO;
        Object sourcePricesObj = fused.get("sourcePrices");
        if (sourcePricesObj instanceof Map<?, ?> sourcePrices && !sourcePrices.isEmpty()) {
            for (Object value : sourcePrices.values()) {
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
        data.put("sourcePrices", sourcePricesObj);
        data.put("timestamp", toUtcTimestampString(fused.get("timestamp")));
        return ApiResponse.success(data);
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
