package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.Trade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelTrainingGovernanceService;
import com.crypto.api.service.ModelTrainingPersistenceService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.ModelVersionRegistry;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分析增强接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@RestController
@RequestMapping("/api/analysis")
public class AnalysisAdvancedController {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final AnalysisService analysisService;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunPersistenceService persistenceService;
    private final ClickHouseRepository clickHouseRepository;
    private final OnChainAnalyticsRepository onChainAnalyticsRepository;
    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final ModelOutcomeRecommendationService modelOutcomeRecommendationService;
    private final ModelGateMonitorService modelGateMonitorService;
    private final ModelProperties modelProperties;

    @Autowired(required = false)
    private ModelTrainingGovernanceService modelTrainingGovernanceService;

    @Autowired
    public AnalysisAdvancedController(AnalysisService analysisService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            ClickHouseRepository clickHouseRepository,
            OnChainAnalyticsRepository onChainAnalyticsRepository,
            DqIncidentMonitorService dqIncidentMonitorService,
            ModelOutcomeRecommendationService modelOutcomeRecommendationService,
            ModelGateMonitorService modelGateMonitorService,
            ModelProperties modelProperties) {
        this.modelProperties = modelProperties;
        this.analysisService = analysisService;
        this.backtestRunStore = backtestRunStore;
        this.persistenceService = persistenceService;
        this.clickHouseRepository = clickHouseRepository;
        this.onChainAnalyticsRepository = onChainAnalyticsRepository;
        this.dqIncidentMonitorService = dqIncidentMonitorService;
        this.modelOutcomeRecommendationService = modelOutcomeRecommendationService;
        this.modelGateMonitorService = modelGateMonitorService;
    }

    public AnalysisAdvancedController(AnalysisService analysisService,
            BacktestRunStore backtestRunStore,
            BacktestRunPersistenceService persistenceService,
            ClickHouseRepository clickHouseRepository,
            DqIncidentMonitorService dqIncidentMonitorService,
            ModelOutcomeRecommendationService modelOutcomeRecommendationService,
            ModelGateMonitorService modelGateMonitorService) {
        this(analysisService, backtestRunStore, persistenceService, clickHouseRepository, null,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties());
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
        data.put("timeframeConfluence", analysisService.getMultiTimeframeConfluence(symbol));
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
        data.put("gapReport", dqIncidentMonitorService.getCurrentGapReport());
        data.put("remediationHistory", dqIncidentMonitorService.getRecentRemediationAudits(10));
        data.put("manualOverride", dqIncidentMonitorService.getCurrentManualOverride());
        data.put("manualOverrideHistory", dqIncidentMonitorService.getRecentManualOverrideAudits(10));
        data.put("acknowledgement", dqIncidentMonitorService.getCurrentAcknowledgement());
        data.put("acknowledgementHistory", dqIncidentMonitorService.getRecentAcknowledgementAudits(10));
        data.put("lifecycleHistory", dqIncidentMonitorService.getRecentIncidentLifecycleAudits(10));
        withoutOperatorDetailsUnlessOperator(data);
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
        String effectiveTimeframe = normalizeTimeframe(timeframe);
        Map<String, Object> recommendation = resolveModelRecommendation(symbol, model, 72);
        ModelGateMonitorService.ModelGateSnapshot gate = modelGateMonitorService.getCurrentOrEvaluateGate(symbol, 72);
        String effectiveModel = resolveEffectiveModel(model, recommendation, gate);
        boolean activeWritePath = model == null || model.isBlank();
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
        // FR-04：判定 STABLE / WARNING / ALERT 的阈值，与 RuleBasedSignalScheduler 读同一份配置
        ModelProperties.DriftThreshold drift = modelProperties.getDrift();
        data.put("thresholds", Map.of(
                "warn", drift.getWarnThreshold(),
                "alert", drift.getAlertThreshold(),
                "windowMinutes", drift.getWindowMinutes()));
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
        Double avgReturnBps = averageOf(items, "return_bps");
        Double avgAlignedReturnBps = averageOf(items, "aligned_return_bps");
        Double avgMaxAdverseExcursionBps = averageOf(items, "max_adverse_excursion_bps");
        int sampleCount = items.size();
        long observedOutcomeCount = items.stream()
                .filter(this::hasObservedOutcome)
                .count();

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
        data.put("horizonMinutes", horizonMinutes);
        data.put("hitCount", hitCount);
        data.put("missCount", missCount);
        data.put("neutralCount", neutralCount);
        // 没有样本时命中率与覆盖率未知（null），不能以 0 代替（FR-05）。
        data.put("hitRate", items.isEmpty() ? null : (double) hitCount / items.size() * 100);
        data.put("avgReturnBps", avgReturnBps);
        data.put("avgAlignedReturnBps", avgAlignedReturnBps);
        data.put("avgMaxAdverseExcursionBps", avgMaxAdverseExcursionBps);
        data.put("sampleCount", sampleCount);
        data.put("observedOutcomeCount", observedOutcomeCount);
        data.put("outcomeCoverage", sampleCount == 0 ? null : (double) observedOutcomeCount / sampleCount * 100);
        // ads_signal_outcome_eval_1m 只保存按真实成交价评估的结果（entry/exit_price），不含合成样本，
        // 合成暴露按数据源定义恒为 0，是事实值而非缺测兜底。
        data.put("syntheticExposure", 0.0d);
        data.put("metricScope", "OBSERVED_OUTCOME");
        data.put("provenance", "CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M");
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

    @GetMapping("/model/governance")
    public ApiResponse<Map<String, Object>> modelGovernance(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) Integer recentHours) {
        int safeRecentHours = recentHours == null || recentHours <= 0 ? 72 : Math.min(recentHours, 24 * 30);
        safeRecentHours = Math.max(24, safeRecentHours);
        ModelGateMonitorService.ModelGovernanceSnapshot governance =
                modelGateMonitorService.getCurrentOrEvaluateGovernance(symbol, safeRecentHours);
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol);
        data.put("recentHours", safeRecentHours);
        data.put("governance", governance);
        data.put("physicalRegistry", modelGateMonitorService.getPhysicalRegistrySnapshot(20));
        data.put("history", modelGateMonitorService.getRecentGateAudits(symbol, 10));
        return ApiResponse.success(data);
    }

    @PostMapping("/model/training/runs")
    public ApiResponse<ModelTrainingGovernanceService.TrainingRunSnapshot> startControlledModelTraining(
            @RequestBody Map<String, Object> payload) {
        try {
            return ApiResponse.success(trainingGovernance().startTraining(
                    toTrainingRequest(payload), currentModelRegistryOperator()));
        } catch (ModelTrainingGovernanceService.TrainingLeaseLostException ex) {
            throw BusinessException.conflict(ex.getMessage());
        } catch (ModelTrainingGovernanceService.TrainingRenewalInconclusiveException ex) {
            throw new BusinessException(com.crypto.api.exception.BizCode.SERVICE_UNAVAILABLE, ex.getMessage(), ex);
        } catch (IllegalStateException ex) {
            if (ModelTrainingPersistenceService.ACTIVE_RUN_CONFLICT.equals(ex.getMessage())) {
                throw BusinessException.conflict(ex.getMessage());
            }
            throw BusinessException.badRequest(ex.getMessage());
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @GetMapping("/model/training/runs")
    public ApiResponse<List<ModelTrainingGovernanceService.TrainingRunSnapshot>> recentControlledModelTrainingRuns(
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.success(trainingGovernance().recentTrainingRuns(limit));
    }

    @PostMapping("/model/training/shadow-comparisons")
    public ApiResponse<ModelTrainingGovernanceService.ShadowComparisonSnapshot> executeModelShadowComparison(
            @RequestBody Map<String, Object> payload) {
        try {
            return ApiResponse.success(trainingGovernance().executeReadOnlyShadowComparison(
                    toShadowExecutionRequest(payload), currentModelRegistryOperator()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @GetMapping("/model/training/shadow-comparisons")
    public ApiResponse<List<ModelTrainingGovernanceService.ShadowComparisonSnapshot>> recentModelShadowComparisons(
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.success(trainingGovernance().recentShadowComparisons(limit));
    }

    @PostMapping("/model/registry/register")
    public ApiResponse<ModelVersionRegistry.PhysicalModelRegistryEntry> registerModelArtifact(
            @RequestBody Map<String, Object> payload) {
        try {
            return ApiResponse.success(modelGateMonitorService.registerModelArtifact(
                    toModelRegistryRegistration(payload, currentModelRegistryOperator())));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @PostMapping("/model/registry/approve")
    public ApiResponse<ModelVersionRegistry.ModelRegistryTransitionResult> approveModelArtifact(
            @RequestBody Map<String, Object> payload) {
        try {
            return ApiResponse.success(modelGateMonitorService.approveModelArtifact(
                    toModelRegistryTransitionRequest(
                            payload, currentModelRegistryOperator(), "model artifact approved by operator")));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @PostMapping("/model/registry/promote")
    public ApiResponse<ModelVersionRegistry.ModelRegistryTransitionResult> promoteModelArtifact(
            @RequestBody Map<String, Object> payload) {
        try {
            return ApiResponse.success(modelGateMonitorService.promoteModelArtifact(
                    toModelRegistryTransitionRequest(
                            payload, currentModelRegistryOperator(), "model artifact promoted by operator")));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @PostMapping("/model/registry/rollback")
    public ApiResponse<ModelVersionRegistry.ModelRegistryTransitionResult> rollbackModelArtifact(
            @RequestBody Map<String, Object> payload) {
        try {
            return ApiResponse.success(modelGateMonitorService.rollbackModelArtifact(
                    toModelRegistryTransitionRequest(
                            payload, currentModelRegistryOperator(), "model artifact rolled back by operator")));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @GetMapping("/timeframe/confluence")
    public ApiResponse<Map<String, Object>> timeframeConfluence(
            @RequestParam(defaultValue = "BTC-USDT") String symbol) {
        return ApiResponse.success(analysisService.getMultiTimeframeConfluence(symbol));
    }

    @GetMapping("/risk/decision")
    public ApiResponse<Map<String, Object>> riskDecision(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(required = false) BigDecimal accountEquity,
            @RequestParam(required = false) Double riskPct) {
        return ApiResponse.success(analysisService.getRealtimeRiskDecision(symbol, accountEquity, riskPct));
    }

    @GetMapping("/onchain/exchange-flow")
    public ApiResponse<Map<String, Object>> onChainExchangeFlow(
            @RequestParam(defaultValue = "BTC-USDT") String symbol,
            @RequestParam(defaultValue = "72") int recentHours,
            @RequestParam(defaultValue = "24") int limit) {
        int safeRecentHours = Math.max(1, Math.min(recentHours <= 0 ? 72 : recentHours, 24 * 30));
        int safeLimit = Math.max(1, Math.min(limit, 200));
        Map<String, Object> summary = onChainAnalyticsRepository == null
                ? Map.of("std_symbol", symbol, "recentHours", safeRecentHours, "status", "DISABLED")
                : onChainAnalyticsRepository.queryExchangeFlowSummary(symbol, safeRecentHours);
        List<Map<String, Object>> items = onChainAnalyticsRepository == null
                ? List.of()
                : onChainAnalyticsRepository.queryRecentExchangeFlows(symbol, safeRecentHours, safeLimit);
        Map<String, Object> labelCoverage = onChainAnalyticsRepository == null
                ? Map.of("std_symbol", symbol, "recentHours", safeRecentHours, "status", "DISABLED")
                : onChainAnalyticsRepository.queryLabelCoverage(symbol, safeRecentHours);
        Map<String, Object> data = new HashMap<>();
        data.put("symbol", symbol == null ? "" : symbol);
        data.put("recentHours", safeRecentHours);
        data.put("summary", summary);
        data.put("items", items);
        data.put("labelCoverage", labelCoverage);
        data.put("evidenceScore", buildOnChainEvidenceScore(summary, labelCoverage, items));
        data.put("evidenceSource", "ads_onchain_exchange_flow_1h");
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
        data.put("gapReport", dqIncidentMonitorService.getCurrentGapReport());
        data.put("remediationHistory", dqIncidentMonitorService.getRecentRemediationAudits(10));
        data.put("manualOverride", dqIncidentMonitorService.getCurrentManualOverride());
        data.put("manualOverrideHistory", dqIncidentMonitorService.getRecentManualOverrideAudits(10));
        data.put("acknowledgement", dqIncidentMonitorService.getCurrentAcknowledgement());
        data.put("acknowledgementHistory", dqIncidentMonitorService.getRecentAcknowledgementAudits(10));
        data.put("lifecycleHistory", dqIncidentMonitorService.getRecentIncidentLifecycleAudits(10));
        withoutOperatorDetailsUnlessOperator(data);
        data.put("items", items);
        return ApiResponse.success(data);
    }

    /**
     * 运维信息（操作人、备注、工单）只给 ADMIN / OPS（FR-28、N-11）。隔离台汇总与质量报告给出同样 6 段运维记录，
     * 两处都经这里剥离，不再各写一份。
     */
    private static void withoutOperatorDetailsUnlessOperator(Map<String, Object> data) {
        if (com.crypto.api.security.CurrentUserContext.isAdmin() || com.crypto.api.security.CurrentUserContext.isOps()) {
            return;
        }
        for (String section : List.of("remediationHistory", "manualOverride", "manualOverrideHistory",
                "acknowledgement", "acknowledgementHistory", "lifecycleHistory")) {
            data.put(section, com.crypto.api.service.DqOperatorDetails.withoutOperatorDetails(data.get(section)));
        }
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

    private Map<String, Object> buildOnChainEvidenceScore(
            Map<String, Object> summary,
            Map<String, Object> labelCoverage,
            List<Map<String, Object>> items) {
        double flowConfidence = clamp01(safeMetric(summary.get("confidence")));
        double labelCoverageRatio = clamp01(safeMetric(labelCoverage.get("label_coverage")));
        double windowDepth = Math.min(1.0d, safeMetric(summary.get("window_count")) / 24.0d);
        double whaleDepth = Math.min(1.0d, safeMetric(summary.get("whale_count")) / 3.0d);
        double score = flowConfidence * 45.0d
                + labelCoverageRatio * 35.0d
                + windowDepth * 10.0d
                + whaleDepth * 10.0d;

        List<String> reasons = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            reasons.add("NO_RECENT_FLOW_WINDOWS");
        }
        if (flowConfidence < 0.5d) {
            reasons.add("LOW_FLOW_CONFIDENCE");
        }
        if (labelCoverageRatio < 0.4d) {
            reasons.add("LOW_LABEL_COVERAGE");
        }
        if (safeMetric(summary.get("transfer_count")) <= 0) {
            reasons.add("NO_TRANSFER_DEPTH");
        }

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("score", BigDecimal.valueOf(score).setScale(2, java.math.RoundingMode.HALF_UP));
        evidence.put("grade", evidenceGrade(score, reasons));
        evidence.put("flowConfidence", BigDecimal.valueOf(flowConfidence).setScale(4, java.math.RoundingMode.HALF_UP));
        evidence.put("labelCoverage", BigDecimal.valueOf(labelCoverageRatio).setScale(4, java.math.RoundingMode.HALF_UP));
        evidence.put("windowDepth", BigDecimal.valueOf(windowDepth).setScale(4, java.math.RoundingMode.HALF_UP));
        evidence.put("whaleDepth", BigDecimal.valueOf(whaleDepth).setScale(4, java.math.RoundingMode.HALF_UP));
        evidence.put("reasons", reasons);
        return evidence;
    }

    private String evidenceGrade(double score, List<String> reasons) {
        if (reasons.contains("NO_RECENT_FLOW_WINDOWS") || reasons.contains("NO_TRANSFER_DEPTH")) {
            return "INSUFFICIENT_EVIDENCE";
        }
        if (score >= 75.0d) {
            return "STRONG";
        }
        if (score >= 55.0d) {
            return "MODERATE";
        }
        return "WEAK";
    }

    private double safeMetric(Object value) {
        double parsed = toDouble(value);
        return parsed < 0 ? 0.0d : parsed;
    }

    private double clamp01(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0d;
        }
        return Math.max(0.0d, Math.min(1.0d, value));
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

    private ModelTrainingGovernanceService trainingGovernance() {
        if (modelTrainingGovernanceService == null) {
            throw new IllegalStateException("controlled training governance service is unavailable");
        }
        return modelTrainingGovernanceService;
    }

    private ModelTrainingGovernanceService.TrainingRequest toTrainingRequest(Map<String, Object> payload) {
        Map<String, Object> safe = payload == null ? Map.of() : payload;
        return new ModelTrainingGovernanceService.TrainingRequest(
                stringValue(safe.get("modelName")),
                stringValue(safe.get("modelVersion")),
                stringValue(safe.get("timeframe")),
                stringListValue(safe.get("symbols")),
                intValue(safe.get("lookbackDays")),
                intValue(safe.get("horizonMinutes")),
                intValue(safe.get("sampleLimit")));
    }

    private ModelTrainingGovernanceService.ShadowExecutionRequest toShadowExecutionRequest(
            Map<String, Object> payload) {
        Map<String, Object> safe = payload == null ? Map.of() : payload;
        return new ModelTrainingGovernanceService.ShadowExecutionRequest(
                stringValue(safe.get("trainingRunId")),
                stringValue(safe.get("baselineModelName")),
                stringValue(safe.get("baselineModelVersion")),
                stringListValue(safe.get("symbols")),
                stringValue(safe.get("timeframe")),
                localDateTimeValue(safe.get("start")),
                localDateTimeValue(safe.get("end")),
                intValue(safe.get("snapshotLimit")));
    }

    private List<String> stringListValue(Object value) {
        if (!(value instanceof List<?> values)) {
            return List.of();
        }
        return values.stream().map(this::stringValue).toList();
    }

    private java.time.LocalDateTime localDateTimeValue(Object value) {
        String text = stringValue(value);
        if (text.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDateTime.parse(text);
        } catch (java.time.format.DateTimeParseException ex) {
            return null;
        }
    }

    private int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(stringValue(value));
        } catch (Exception ex) {
            return 0;
        }
    }

    private ModelVersionRegistry.ModelRegistryRegistration toModelRegistryRegistration(
            Map<String, Object> payload,
            String operator) {
        Map<String, Object> safePayload = payload == null ? Map.of() : payload;
        Map<String, Object> artifacts = mapValue(safePayload.get("artifacts"));
        String metricsJson = stringValue(safePayload.get("metricsJson"));
        if (metricsJson.isBlank() && safePayload.containsKey("metrics")) {
            metricsJson = toJson(safePayload.get("metrics"));
        }
        return new ModelVersionRegistry.ModelRegistryRegistration(
                stringOrDefault(safePayload.get("role"), "canary"),
                stringValue(safePayload.get("modelName")),
                stringValue(safePayload.get("modelVersion")),
                stringValue(safePayload.get("featureVersion")),
                stringValue(safePayload.get("trainingWindow")),
                firstNonBlank(
                        stringValue(safePayload.get("artifactUri")),
                        stringValue(artifacts.get("model")),
                        stringValue(artifacts.get("uri"))),
                firstNonBlank(
                        stringValue(safePayload.get("artifactSha256")),
                        stringValue(artifacts.get("modelSha256")),
                        stringValue(artifacts.get("sha256"))),
                stringValue(safePayload.get("trainingDataset")),
                metricsJson,
                stringOrDefault(safePayload.get("status"), "REGISTERED"),
                operator,
                stringOrDefault(safePayload.get("reason"), "model registry api registration"));
    }

    private ModelVersionRegistry.ModelRegistryTransitionRequest toModelRegistryTransitionRequest(
            Map<String, Object> payload,
            String operator,
            String defaultReason) {
        Map<String, Object> safePayload = payload == null ? Map.of() : payload;
        return new ModelVersionRegistry.ModelRegistryTransitionRequest(
                stringValue(safePayload.get("role")),
                firstNonBlank(
                        stringValue(safePayload.get("modelName")),
                        stringValue(safePayload.get("model"))),
                firstNonBlank(
                        stringValue(safePayload.get("modelVersion")),
                        stringValue(safePayload.get("version"))),
                operator,
                stringOrDefault(safePayload.get("reason"), defaultReason));
    }

    private String currentModelRegistryOperator() {
        return CurrentUserContext.usernameOrDefault("system");
    }

    private Map<String, Object> mapValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key != null) {
                    result.put(String.valueOf(key), item);
                }
            });
            return result;
        }
        return Map.of();
    }

    private String toJson(Object value) {
        try {
            return OBJECT_MAPPER.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private String stringOrDefault(Object value, String fallback) {
        String stringValue = stringValue(value);
        return stringValue.isBlank() ? fallback : stringValue;
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 指定字段在样本中的平均值；没有任何可解析的值时返回 null（未知），不以 0 代替。 */
    private Double averageOf(List<Map<String, Object>> items, String field) {
        java.util.OptionalDouble average = items.stream()
                .map(item -> toDouble(item.get(field)))
                .filter(value -> value > -999999)
                .mapToDouble(Double::doubleValue)
                .average();
        return average.isPresent() ? average.getAsDouble() : null;
    }

    private boolean hasObservedOutcome(Map<String, Object> item) {
        return item != null && !stringValue(item.get("outcome")).isBlank();
    }

    /** 模型信号只按这些周期生成（特征快照的周期，见 ModelProperties.featureTimeframes）；不传为 1m。 */
    private static final List<String> SIGNAL_TIMEFRAMES = List.of("1m", "5m", "15m", "1h");

    private String normalizeTimeframe(String timeframe) {
        if (timeframe == null || timeframe.isBlank()) {
            return "1m";
        }
        String value = timeframe.trim();
        if (!SIGNAL_TIMEFRAMES.contains(value)) {
            // FR-24：此前静默改成 1m，调用方拿到的是另一个周期的信号
            throw BusinessException.badRequest("不支持的 timeframe：" + value + "，模型信号只有 "
                    + String.join("、", SIGNAL_TIMEFRAMES));
        }
        return value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private List<Map<String, Object>> safeRows(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows;
    }
}
