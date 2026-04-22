package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.service.AnalysisService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 套利工作台 API。
 *
 * <p>围绕独立套利作业产出的 {@code ads_arbitrage_alerts / crypto-arbitrage} 提供
 * 查询与产品消费入口，避免高价值数据继续停留在“有表无产品”的状态。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v2/arbitrage")
public class ArbitrageV2Controller {

    private final AnalysisService analysisService;

    @GetMapping("/opportunities")
    public ApiResponse<Map<String, Object>> opportunities(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String exchange,
            @RequestParam(required = false) Double minSpreadPct,
            @RequestParam(defaultValue = "24") int recentHours,
            @RequestParam(defaultValue = "120") int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(10, Math.min(limit, 500));
        int summaryLimit = Math.max(safeLimit * 5, 1000);

        List<Map<String, Object>> independentItems = normalizeSourceItems(
                analysisService.getArbitrageAlerts(symbol, exchange, minSpreadPct, safeHours, summaryLimit),
                "independent_job",
                "独立套利作业");
        List<Map<String, Object>> mainlineItems = normalizeSourceItems(
                analysisService.getMainlineArbitrageAlerts(symbol, exchange, minSpreadPct, safeHours, summaryLimit),
                "mainline_alert",
                "主链实时套利预警");
        List<Map<String, Object>> mergedItems = mergeItems(independentItems, mainlineItems);

        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol == null ? "" : symbol);
        data.put("exchange", exchange == null ? "" : exchange);
        data.put("minSpreadPct", minSpreadPct == null ? 0.0d : Math.max(minSpreadPct, 0.0d));
        data.put("recentHours", safeHours);
        data.put("summary", buildSummary(mergedItems, safeHours));
        data.put("topSymbols", buildTopSymbols(mergedItems, 8));
        data.put("topRoutes", buildTopRoutes(mergedItems, 8));
        data.put("sourceBreakdown", buildSourceBreakdown(independentItems, mainlineItems));
        data.put("items", mergedItems.size() > safeLimit ? List.copyOf(mergedItems.subList(0, safeLimit)) : mergedItems);
        data.put("timestamp", System.currentTimeMillis());
        return ApiResponse.success(data);
    }

    private List<Map<String, Object>> normalizeSourceItems(List<Map<String, Object>> items, String sourceType, String sourceLabel) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (Map<String, Object> item : items) {
            if (item == null || item.isEmpty()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>(item);
            row.putIfAbsent("source_type", sourceType);
            row.putIfAbsent("source_label", sourceLabel);
            row.put("symbol", stringValue(row.get("symbol")));
            row.put("route", normalizeRoute(row));
            row.put("spread_pct", toDouble(row.get("spread_pct")));
            row.put("exchange_count", toInt(row.get("exchange_count"), 2));
            row.put("duration_ms", toLong(row.get("duration_ms")));
            row.put("detected_at", normalizeDetectedAt(row.get("detected_at")));
            normalized.add(row);
        }
        return normalized;
    }

    private List<Map<String, Object>> mergeItems(List<Map<String, Object>> independentItems, List<Map<String, Object>> mainlineItems) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (Map<String, Object> item : independentItems) {
            merged.put(itemKey(item), item);
        }
        for (Map<String, Object> item : mainlineItems) {
            merged.putIfAbsent(itemKey(item), item);
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(
                        item -> (LocalDateTime) item.getOrDefault("detected_at", LocalDateTime.MIN),
                        Comparator.reverseOrder()))
                .toList();
    }

    private Map<String, Object> buildSummary(List<Map<String, Object>> items, int recentHours) {
        List<Double> spreads = items.stream()
                .map(item -> toDouble(item.get("spread_pct")))
                .filter(value -> value > 0.0d)
                .toList();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total_alerts", items.size());
        summary.put("alerts_last_24h", items.size());
        summary.put("active_symbols", items.stream()
                .map(item -> stringValue(item.get("symbol")))
                .filter(symbol -> !symbol.isBlank())
                .distinct()
                .count());
        summary.put("avg_spread_pct", spreads.stream().mapToDouble(Double::doubleValue).average().orElse(0.0d));
        summary.put("max_spread_pct", spreads.stream().mapToDouble(Double::doubleValue).max().orElse(0.0d));
        summary.put("latest_detected_at", items.isEmpty() ? null : items.getFirst().get("detected_at"));
        summary.put("recent_hours", recentHours);
        return summary;
    }

    private List<Map<String, Object>> buildTopSymbols(List<Map<String, Object>> items, int limit) {
        return items.stream()
                .filter(item -> !stringValue(item.get("symbol")).isBlank())
                .collect(Collectors.groupingBy(
                        item -> stringValue(item.get("symbol")),
                        LinkedHashMap::new,
                        Collectors.toList()))
                .entrySet().stream()
                .map(entry -> {
                    double maxSpreadPct = entry.getValue().stream()
                            .map(item -> toDouble(item.get("spread_pct")))
                            .max(Double::compareTo)
                            .orElse(0.0d);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("symbol", entry.getKey());
                    row.put("alert_count", entry.getValue().size());
                    row.put("max_spread_pct", maxSpreadPct);
                    return row;
                })
                .sorted(Comparator
                        .comparing((Map<String, Object> row) -> toLong(row.get("alert_count")), Comparator.reverseOrder())
                        .thenComparing(row -> toDouble(row.get("max_spread_pct")), Comparator.reverseOrder()))
                .limit(limit)
                .toList();
    }

    private List<Map<String, Object>> buildTopRoutes(List<Map<String, Object>> items, int limit) {
        return items.stream()
                .filter(item -> !stringValue(item.get("route")).isBlank())
                .collect(Collectors.groupingBy(
                        item -> stringValue(item.get("route")),
                        LinkedHashMap::new,
                        Collectors.toList()))
                .entrySet().stream()
                .map(entry -> {
                    List<Double> spreads = entry.getValue().stream()
                            .map(item -> toDouble(item.get("spread_pct")))
                            .filter(value -> value > 0.0d)
                            .toList();
                    Map<String, Object> sample = entry.getValue().getFirst();
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("route", entry.getKey());
                    row.put("alert_count", entry.getValue().size());
                    row.put("avg_spread_pct", spreads.stream().mapToDouble(Double::doubleValue).average().orElse(0.0d));
                    row.put("max_spread_pct", spreads.stream().mapToDouble(Double::doubleValue).max().orElse(0.0d));
                    row.put("low_exchange", sample.get("low_exchange"));
                    row.put("high_exchange", sample.get("high_exchange"));
                    return row;
                })
                .sorted(Comparator
                        .comparing((Map<String, Object> row) -> toLong(row.get("alert_count")), Comparator.reverseOrder())
                        .thenComparing(row -> toDouble(row.get("max_spread_pct")), Comparator.reverseOrder()))
                .limit(limit)
                .toList();
    }

    private Map<String, Object> buildSourceBreakdown(List<Map<String, Object>> independentItems, List<Map<String, Object>> mainlineItems) {
        Map<String, Object> breakdown = new LinkedHashMap<>();
        breakdown.put("independentJobCount", independentItems.size());
        breakdown.put("mainlineAlertCount", mainlineItems.size());
        breakdown.put("independentJobEnabled", !independentItems.isEmpty());
        breakdown.put("mainlineAlertEnabled", !mainlineItems.isEmpty());
        return breakdown;
    }

    private String itemKey(Map<String, Object> item) {
        return String.join("|",
                stringValue(item.get("source_type")),
                stringValue(item.get("symbol")),
                stringValue(item.get("route")),
                String.valueOf(Objects.requireNonNullElse(item.get("detected_at"), "")));
    }

    private String normalizeRoute(Map<String, Object> row) {
        String route = stringValue(row.get("route"));
        if (!route.isBlank()) {
            return route;
        }
        String lowExchange = stringValue(row.get("low_exchange"));
        String highExchange = stringValue(row.get("high_exchange"));
        if (lowExchange.isBlank() || highExchange.isBlank()) {
            return "";
        }
        return lowExchange + " -> " + highExchange;
    }

    private LocalDateTime normalizeDetectedAt(Object value) {
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value == null) {
            return LocalDateTime.MIN;
        }
        try {
            return LocalDateTime.parse(String.valueOf(value).replace(' ', 'T'));
        } catch (Exception ex) {
            return LocalDateTime.MIN;
        }
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private double toDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return 0.0d;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception ex) {
            return 0.0d;
        }
    }

    private long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception ex) {
            return 0L;
        }
    }

    private int toInt(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception ex) {
            return fallback;
        }
    }
}
