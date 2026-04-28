package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.Trade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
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
    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final ModelOutcomeRecommendationService modelOutcomeRecommendationService;
    private final ModelGateMonitorService modelGateMonitorService;

    public AnalysisV2Controller(AnalysisService analysisService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            ClickHouseRepository clickHouseRepository,
            DqIncidentMonitorService dqIncidentMonitorService,
            ModelOutcomeRecommendationService modelOutcomeRecommendationService,
            ModelGateMonitorService modelGateMonitorService) {
        this.analysisService = analysisService;
        this.backtestRunStore = backtestRunStore;
        this.persistenceService = persistenceService;
        this.clickHouseRepository = clickHouseRepository;
        this.dqIncidentMonitorService = dqIncidentMonitorService;
        this.modelOutcomeRecommendationService = modelOutcomeRecommendationService;
        this.modelGateMonitorService = modelGateMonitorService;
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

    @GetMapping("/backtest/runs/recent")
    public ApiResponse<List<Map<String, Object>>> recentBacktestRuns(
            @RequestParam(defaultValue = "20") int limit) {
        List<Map<String, Object>> runs = persistenceService.listRecentRuns(limit);
        return ApiResponse.success(runs);
    }

    @GetMapping("/attribution/{runId}")
    public ApiResponse<Map<String, Object>> attribution(@PathVariable String runId) {
        BacktestResult result = resolveAccessibleRun(runId);
        if (result == null) {
            throw new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "run not found: " + runId);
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
        Map<String, Object> quarantineSummary = clickHouseRepository.queryDqQuarantineSummary(24);
        List<Map<String, Object>> quarantineReasons = clickHouseRepository.queryDqQuarantineReasonSummary(24, 5);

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
        double avgOutlierRate = dqTrend.stream()
                .map(row -> toDouble(row.get("outlier_rate")))
                .filter(rate -> rate >= 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        double avgSourceCoverage = sourceTrend.stream()
                .map(row -> toDouble(row.get("global_coverage")))
                .filter(coverage -> coverage >= 0)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        Map<String, Object> latestDq = dqTrend.isEmpty() ? Map.of() : dqTrend.get(0);
        Map<String, Object> latestSourceHealth = sourceTrend.isEmpty() ? Map.of() : sourceTrend.get(0);

        Map<String, Object> data = new HashMap<>();
        data.put("avgDqScore", avgDqScore);
        data.put("avgMissingRate", avgMissingRate);
        data.put("avgCoverage", avgCoverage);
        data.put("avgOutlierRate", avgOutlierRate);
        data.put("avgSourceCoverage", avgSourceCoverage);
        data.put("latestDq", latestDq);
        data.put("latestSourceHealth", latestSourceHealth);
        data.put("dqTrend", dqTrend);
        data.put("sourceTrend", sourceTrend);
        data.put("quarantineSummary", quarantineSummary);
        data.put("quarantineReasons", quarantineReasons);
        data.put("incident", dqIncidentMonitorService.getCurrentSnapshot());
        data.put("remediation", dqIncidentMonitorService.getCurrentRemediationPlan());
        data.put("remediationHistory", dqIncidentMonitorService.getRecentRemediationAudits(10));
        data.put("manualOverride", dqIncidentMonitorService.getCurrentManualOverride());
        data.put("manualOverrideHistory", dqIncidentMonitorService.getRecentManualOverrideAudits(10));
        data.put("acknowledgement", dqIncidentMonitorService.getCurrentAcknowledgement());
        data.put("acknowledgementHistory", dqIncidentMonitorService.getRecentAcknowledgementAudits(10));
        data.put("lifecycleHistory", dqIncidentMonitorService.getRecentIncidentLifecycleAudits(10));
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
            @RequestParam(required = false) String timeframe,
            @RequestParam(defaultValue = "120") int limit) {
        Map<String, Object> recommendation = resolveModelRecommendation(symbol, model, 72);
        ModelGateMonitorService.ModelGateSnapshot gate = modelGateMonitorService.getCurrentOrEvaluateGate(symbol, 72);
        String effectiveModel = resolveEffectiveModel(model, recommendation, gate);
        boolean activeWritePath = model == null || model.isBlank();
        String effectiveTimeframe = normalizeTimeframe(timeframe);
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("timeframe", effectiveTimeframe);
        data.put("model", effectiveModel);
        data.put("requestedModel", model == null ? "" : model);
        data.put("effectiveModel", effectiveModel);
        data.put("activeWritePath", activeWritePath);
        data.put("recommendation", recommendation);
        data.put("gate", gate);
        data.put("gateHistory", modelGateMonitorService.getRecentGateAudits(symbol, 5));
        data.put("items", activeWritePath
                ? analysisService.getActiveModelSignals(symbol, effectiveTimeframe, limit)
                : analysisService.getModelSignals(symbol, effectiveModel, effectiveTimeframe, limit));
        return ApiResponse.success(data);
    }

    @GetMapping("/model/drift")
    public ApiResponse<Map<String, Object>> modelDrift(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) String model,
            @RequestParam(defaultValue = "48") int limit) {
        Map<String, Object> recommendation = resolveModelRecommendation(symbol, model, 72);
        ModelGateMonitorService.ModelGateSnapshot gate = modelGateMonitorService.getCurrentOrEvaluateGate(symbol, 72);
        String effectiveModel = resolveEffectiveModel(model, recommendation, gate);
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("model", effectiveModel);
        data.put("requestedModel", model == null ? "" : model);
        data.put("effectiveModel", effectiveModel);
        data.put("recommendation", recommendation);
        data.put("gate", gate);
        data.put("gateHistory", modelGateMonitorService.getRecentGateAudits(symbol, 5));
        data.put("items", analysisService.getModelDrift(symbol, effectiveModel, limit));
        return ApiResponse.success(data);
    }

    @GetMapping("/model/outcomes")
    public ApiResponse<Map<String, Object>> modelOutcomes(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) Integer horizonMinutes,
            @RequestParam(defaultValue = "120") int limit) {
        int effectiveRecentHours = resolveGateLookbackHours(horizonMinutes);
        Map<String, Object> recommendation = resolveModelRecommendation(symbol, model, effectiveRecentHours);
        ModelGateMonitorService.ModelGateSnapshot gate = modelGateMonitorService.getCurrentOrEvaluateGate(symbol, effectiveRecentHours);
        String effectiveModel = resolveEffectiveModel(model, recommendation, gate);
        boolean activePath = isBlank(model);
        List<Map<String, Object>> items = safeRows(activePath
                ? analysisService.getActiveModelSignalOutcomes(symbol, horizonMinutes, limit)
                : analysisService.getModelSignalOutcomes(symbol, effectiveModel, horizonMinutes, limit));
        long hitCount = items.stream()
                .filter(item -> "HIT".equalsIgnoreCase(String.valueOf(item.get("outcome"))))
                .count();
        long missCount = items.stream()
                .filter(item -> "MISS".equalsIgnoreCase(String.valueOf(item.get("outcome"))))
                .count();
        long neutralCount = items.stream()
                .filter(item -> "NEUTRAL".equalsIgnoreCase(String.valueOf(item.get("outcome"))))
                .count();
        double avgReturnBps = items.stream()
                .map(item -> toDouble(item.get("return_bps")))
                .filter(value -> value > -999999)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        double avgAlignedReturnBps = items.stream()
                .map(item -> toDouble(item.get("aligned_return_bps")))
                .filter(value -> value > -999999)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);

        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("model", effectiveModel);
        data.put("requestedModel", model == null ? "" : model);
        data.put("effectiveModel", effectiveModel);
        data.put("activePath", activePath);
        data.put("pathType", activePath ? "ACTIVE" : "COMPARE");
        data.put("recommendation", recommendation);
        data.put("gate", gate);
        data.put("gateHistory", modelGateMonitorService.getRecentGateAudits(symbol, 5));
        data.put("horizonMinutes", horizonMinutes == null ? 0 : horizonMinutes);
        data.put("hitCount", hitCount);
        data.put("missCount", missCount);
        data.put("neutralCount", neutralCount);
        data.put("hitRate", items.isEmpty() ? 0.0 : (double) hitCount / items.size() * 100);
        data.put("avgReturnBps", avgReturnBps);
        data.put("avgAlignedReturnBps", avgAlignedReturnBps);
        data.put("items", items);
        return ApiResponse.success(data);
    }

    @GetMapping("/model/scorecard")
    public ApiResponse<Map<String, Object>> modelOutcomeScorecard(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) Integer recentHours,
            @RequestParam(defaultValue = "12") int limit) {
        int safeRecentHours = recentHours == null || recentHours <= 0 ? 72 : recentHours;
        List<Map<String, Object>> items = safeRows(
                analysisService.getModelOutcomeScorecards(symbol, model, safeRecentHours, limit));
        List<Map<String, Object>> activeItems = safeRows(
                analysisService.getActiveModelOutcomeScorecards(symbol, safeRecentHours, limit));
        Map<String, Object> best = items.isEmpty() ? Map.of() : items.get(0);
        Map<String, Object> activeBest = activeItems.isEmpty() ? Map.of() : activeItems.get(0);
        ModelGateMonitorService.ModelGateSnapshot gate = modelGateMonitorService.getCurrentOrEvaluateGate(symbol, safeRecentHours);

        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("model", model == null ? "" : model);
        data.put("recentHours", safeRecentHours);
        data.put("best", best);
        data.put("activeBest", activeBest);
        data.put("pathType", "COMPARE");
        data.put("activePathType", "ACTIVE");
        data.put("recommendation", modelOutcomeRecommendationService.recommend(symbol, safeRecentHours, items));
        data.put("gate", gate);
        data.put("gateHistory", modelGateMonitorService.getRecentGateAudits(symbol, 5));
        data.put("items", items);
        data.put("activeItems", activeItems);
        return ApiResponse.success(data);
    }

    @GetMapping("/model/gate")
    public ApiResponse<Map<String, Object>> modelGate(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) Integer recentHours) {
        int safeRecentHours = recentHours == null || recentHours <= 0 ? 72 : recentHours;
        ModelGateMonitorService.ModelGateSnapshot gate = modelGateMonitorService.getCurrentOrEvaluateGate(symbol, safeRecentHours);
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("recentHours", safeRecentHours);
        data.put("gate", gate);
        data.put("history", modelGateMonitorService.getRecentGateAudits(symbol, 10));
        return ApiResponse.success(data);
    }

    @GetMapping("/dq/quarantine")
    public ApiResponse<Map<String, Object>> dqQuarantine(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String exchange,
            @RequestParam(required = false) String reasonCode,
            @RequestParam(defaultValue = "120") int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        List<Map<String, Object>> items = analysisService.getDqQuarantineEvents(symbol, exchange, reasonCode, safeLimit);
        Map<String, Object> summary = clickHouseRepository.queryDqQuarantineSummary(24);
        List<Map<String, Object>> reasons = clickHouseRepository.queryDqQuarantineReasonSummary(24, 5);

        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol == null ? "" : symbol);
        data.put("exchange", exchange == null ? "" : exchange);
        data.put("reasonCode", reasonCode == null ? "" : reasonCode);
        data.put("summary", summary);
        data.put("topReasons", reasons);
        data.put("incident", dqIncidentMonitorService.getCurrentSnapshot());
        data.put("remediation", dqIncidentMonitorService.getCurrentRemediationPlan());
        data.put("remediationHistory", dqIncidentMonitorService.getRecentRemediationAudits(10));
        data.put("manualOverride", dqIncidentMonitorService.getCurrentManualOverride());
        data.put("manualOverrideHistory", dqIncidentMonitorService.getRecentManualOverrideAudits(10));
        data.put("acknowledgement", dqIncidentMonitorService.getCurrentAcknowledgement());
        data.put("acknowledgementHistory", dqIncidentMonitorService.getRecentAcknowledgementAudits(10));
        data.put("lifecycleHistory", dqIncidentMonitorService.getRecentIncidentLifecycleAudits(10));
        data.put("items", items);
        return ApiResponse.success(data);
    }

    private double toDouble(Object value) {
        if (value == null) {
            return -1000000.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception ex) {
            return -1000000.0;
        }
    }

    int resolveGateLookbackHours(Integer horizonMinutes) {
        if (horizonMinutes == null || horizonMinutes <= 0) {
            return 72;
        }
        int horizonHours = (int) Math.ceil(horizonMinutes / 60.0d);
        int lookbackHours = Math.max(24, horizonHours * 2);
        return Math.min(lookbackHours, 24 * 30);
    }

    private Map<String, Object> resolveModelRecommendation(String symbol, String requestedModel, int recentHours) {
        if (!isBlank(requestedModel)) {
            return Map.of();
        }
        List<Map<String, Object>> scorecards = safeRows(
                analysisService.getModelOutcomeScorecards(symbol, "", recentHours, 12));
        return modelOutcomeRecommendationService.recommend(symbol, recentHours, scorecards);
    }

    private String resolveEffectiveModel(String requestedModel,
            Map<String, Object> recommendation,
            ModelGateMonitorService.ModelGateSnapshot gate) {
        if (requestedModel != null && !requestedModel.isBlank()) {
            return requestedModel;
        }
        String gatedSelectedModel = gate == null ? "" : gate.selectedModel();
        if (gatedSelectedModel != null && !gatedSelectedModel.isBlank()) {
            return gatedSelectedModel;
        }
        Object recommended = recommendation == null ? null : recommendation.get("recommendedModel");
        return recommended == null ? "" : String.valueOf(recommended).trim();
    }

    private String normalizeTimeframe(String timeframe) {
        if (timeframe == null || timeframe.isBlank()) {
            return "1m";
        }
        String value = timeframe.trim();
        return switch (value) {
            case "1m", "5m", "15m", "1h" -> value;
            default -> "1m";
        };
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private List<Map<String, Object>> safeRows(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows;
    }
}
