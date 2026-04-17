package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.Trade;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 分析接口 v2
 */
@RestController
@RequestMapping("/api/v2/analysis")
public class AnalysisV2Controller {

    private final AnalysisService analysisService;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunPersistenceService persistenceService;
    private final ClickHouseRepository clickHouseRepository;

    public AnalysisV2Controller(AnalysisService analysisService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            ClickHouseRepository clickHouseRepository) {
        this.analysisService = analysisService;
        this.backtestRunStore = backtestRunStore;
        this.persistenceService = persistenceService;
        this.clickHouseRepository = clickHouseRepository;
    }

    @GetMapping("/factors")
    public ApiResponse<Map<String, Object>> factors(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(defaultValue = "60") int period) {
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("period", period);
        data.put("trend", analysisService.getTrendAnalysis(symbol, period));
        data.put("indicators", analysisService.getTechnicalIndicators(symbol));
        data.put("sentiment", analysisService.getMarketSentiment(symbol));
        return ApiResponse.success(data);
    }

    @GetMapping("/attribution/{runId}")
    public ApiResponse<Map<String, Object>> attribution(@PathVariable String runId) {
        BacktestResult result = resolveAccessibleRun(runId);
        if (result == null) {
            return ApiResponse.notFound("run not found: " + runId);
        }

        List<Trade> sellTrades = result.getTrades().stream()
                .filter(t -> "SELL".equalsIgnoreCase(t.getType()))
                .toList();
        BigDecimal grossProfit = sellTrades.stream()
                .map(Trade::getProfit)
                .filter(p -> p != null && p.compareTo(BigDecimal.ZERO) > 0)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal grossLoss = sellTrades.stream()
                .map(Trade::getProfit)
                .filter(p -> p != null && p.compareTo(BigDecimal.ZERO) < 0)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .abs();

        List<BigDecimal> profits = sellTrades.stream()
                .map(Trade::getProfit)
                .filter(p -> p != null)
                .toList();
        Map<String, Object> pnlStats = buildPnlStats(profits);

        Map<String, SignalStats> bySignal = new HashMap<>();
        for (Trade trade : sellTrades) {
            String signal = trade.getSignal() == null ? "SELL" : trade.getSignal();
            SignalStats stats = bySignal.computeIfAbsent(signal, key -> new SignalStats());
            stats.count++;
            if (trade.getProfit() != null) {
                stats.profit = stats.profit.add(trade.getProfit());
                if (trade.getProfit().compareTo(BigDecimal.ZERO) > 0) {
                    stats.winCount++;
                } else if (trade.getProfit().compareTo(BigDecimal.ZERO) < 0) {
                    stats.lossCount++;
                }
            }
        }
        List<Map<String, Object>> profitBySignal = new ArrayList<>();
        for (Map.Entry<String, SignalStats> entry : bySignal.entrySet()) {
            SignalStats stats = entry.getValue();
            Map<String, Object> row = new HashMap<>();
            row.put("signal", entry.getKey());
            row.put("count", stats.count);
            row.put("profit", stats.profit);
            row.put("winRate", stats.count > 0 ? (double) stats.winCount / stats.count * 100 : 0.0);
            profitBySignal.add(row);
        }

        Map<String, Object> data = new HashMap<>();
        data.put("runId", runId);
        data.put("totalReturn", result.getTotalReturn());
        data.put("maxDrawdown", result.getMaxDrawdown());
        data.put("sharpeRatio", result.getSharpeRatio());
        data.put("tradeCount", result.getTotalTrades());
        data.put("winningTrades", result.getWinningTrades());
        data.put("losingTrades", result.getLosingTrades());
        data.put("grossProfit", grossProfit);
        data.put("grossLoss", grossLoss);
        data.put("avgProfit", result.getAvgProfit());
        data.put("avgLoss", result.getAvgLoss());
        data.put("winRate", result.getWinRate());
        data.put("profitFactor", result.getProfitFactor());
        data.put("totalFees", result.getTotalFees());
        data.put("totalSlippage", result.getTotalSlippage());
        data.put("pnlStats", pnlStats);
        data.put("profitBySignal", profitBySignal);
        return ApiResponse.success(data);
    }

    private BacktestResult resolveAccessibleRun(String runId) {
        if (!persistenceService.canAccessRun(runId)) {
            return null;
        }

        BacktestResult cached = backtestRunStore.get(runId);
        if (cached != null) {
            return cached;
        }

        BacktestResult persisted = persistenceService.loadPersistedResult(runId);
        if (persisted != null) {
            backtestRunStore.put(runId, persisted);
        }
        return persisted;
    }

    private Map<String, Object> buildPnlStats(List<BigDecimal> profits) {
        Map<String, Object> stats = new HashMap<>();
        if (profits == null || profits.isEmpty()) {
            stats.put("min", 0);
            stats.put("max", 0);
            stats.put("p50", 0);
            stats.put("p90", 0);
            return stats;
        }
        List<BigDecimal> sorted = new ArrayList<>(profits);
        sorted.sort(java.util.Comparator.naturalOrder());
        stats.put("min", sorted.get(0));
        stats.put("max", sorted.get(sorted.size() - 1));
        stats.put("p50", percentile(sorted, 0.50));
        stats.put("p90", percentile(sorted, 0.90));
        return stats;
    }

    private BigDecimal percentile(List<BigDecimal> sorted, double p) {
        if (sorted == null || sorted.isEmpty()) {
            return BigDecimal.ZERO;
        }
        int size = sorted.size();
        int index = (int) Math.floor(p * (size - 1));
        if (index < 0) {
            index = 0;
        } else if (index >= size) {
            index = size - 1;
        }
        return sorted.get(index);
    }

    @SuppressWarnings("unused")
    private static class SignalStats {
        int count = 0;
        int winCount = 0;
        int lossCount = 0;
        BigDecimal profit = BigDecimal.ZERO;
    }

    @GetMapping("/anomaly")
    public ApiResponse<Map<String, Object>> anomaly(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(defaultValue = "30") int window) {
        return ApiResponse.success(analysisService.detectAnomalies(symbol, window));
    }

    @GetMapping("/quality-report")
    public ApiResponse<Map<String, Object>> qualityReport(@RequestParam(defaultValue = "120") int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        List<Map<String, Object>> dqTrend = clickHouseRepository.queryDqMetrics(safeLimit);
        List<Map<String, Object>> sourceTrend = clickHouseRepository.querySourceHealthMetrics(safeLimit);

        double avgDqScore = dqTrend.stream()
                .map(row -> toDouble(row.get("avg_score")))
                .filter(score -> score > 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        double avgMissingRate = dqTrend.stream()
                .map(row -> toDouble(row.get("missing_rate")))
                .filter(rate -> rate >= 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        double avgCoverage = dqTrend.stream()
                .map(row -> toDouble(row.get("coverage")))
                .filter(coverage -> coverage >= 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        double avgSourceCoverage = sourceTrend.stream()
                .map(row -> toDouble(row.get("global_coverage")))
                .filter(coverage -> coverage >= 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);

        Map<String, Object> data = new HashMap<>();
        data.put("avgDqScore", avgDqScore);
        data.put("avgMissingRate", avgMissingRate);
        data.put("avgCoverage", avgCoverage);
        data.put("avgSourceCoverage", avgSourceCoverage);
        data.put("dqTrend", dqTrend);
        data.put("sourceTrend", sourceTrend);
        data.put("timestamp", System.currentTimeMillis());
        return ApiResponse.success(data);
    }

    @GetMapping("/drift")
    public ApiResponse<Map<String, Object>> drift(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) String model,
            @RequestParam(defaultValue = "48") int limit) {
        List<Map<String, Object>> items = analysisService.getModelDrift(symbol, model, limit);
        double avgDriftScore = items.stream()
                .map(item -> toDouble(item.get("drift_score")))
                .filter(score -> score >= 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        long alertCount = items.stream()
                .filter(item -> "ALERT".equalsIgnoreCase(String.valueOf(item.get("status"))))
                .count();
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("model", model == null ? "" : model);
        data.put("avgDriftScore", avgDriftScore);
        data.put("alertCount", alertCount);
        data.put("items", items);
        data.put("timestamp", System.currentTimeMillis());
        return ApiResponse.success(data);
    }

    @GetMapping("/model/signals")
    public ApiResponse<Map<String, Object>> modelSignals(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) String model,
            @RequestParam(defaultValue = "120") int limit) {
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("model", model == null ? "" : model);
        data.put("items", analysisService.getModelSignals(symbol, model, limit));
        return ApiResponse.success(data);
    }

    @GetMapping("/model/drift")
    public ApiResponse<Map<String, Object>> modelDrift(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) String model,
            @RequestParam(defaultValue = "48") int limit) {
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("model", model == null ? "" : model);
        data.put("items", analysisService.getModelDrift(symbol, model, limit));
        return ApiResponse.success(data);
    }

    private double toDouble(Object value) {
        if (value == null) {
            return -1.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception ex) {
            return -1.0;
        }
    }
}
