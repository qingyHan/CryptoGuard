package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 模型门控监控服务。
 *
 * <p>把 scorecard recommendation 收口为可执行的 read-path gate：
 * 给出 selectedModel、gateStatus，并保留最近状态变化审计。</p>
 */
@Slf4j
@Service
public class ModelGateMonitorService {

    private static final String JOB_NAME = "model-gate-monitor";
    private static final String GATE_REDIS_KEY_PREFIX = "monitor:model:gate:current:";
    private static final String GATE_AUDIT_REDIS_KEY = "monitor:model:gate:audit";

    private final AnalysisService analysisService;
    private final ModelOutcomeRecommendationService recommendationService;
    private final ModelProperties modelProperties;
    private final RedisTemplate<String, Object> redisTemplate;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    private final AtomicReference<Map<String, ModelGateSnapshot>> latestSnapshots = new AtomicReference<>(Map.of());

    @Value("${crypto.model.gate.refreshEnabled:true}")
    private boolean refreshEnabled;

    @Value("${crypto.model.gate.refreshIntervalMs:300000}")
    private long refreshIntervalMs;

    @Value("${crypto.model.gate.lookbackHours:72}")
    private int gateLookbackHours;

    @Value("${crypto.model.gate.scorecardLimit:12}")
    private int gateScorecardLimit;

    @Value("${crypto.model.gate.auditLimit:50}")
    private int gateAuditLimit;

    public ModelGateMonitorService(AnalysisService analysisService,
            ModelOutcomeRecommendationService recommendationService,
            ModelProperties modelProperties,
            RedisTemplate<String, Object> redisTemplate,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.analysisService = analysisService;
        this.recommendationService = recommendationService;
        this.modelProperties = modelProperties;
        this.redisTemplate = redisTemplate;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedRateString = "${crypto.model.gate.refreshIntervalMs:300000}")
    public void refresh() {
        if (!refreshEnabled || !modelProperties.isEnabled()) {
            return;
        }
        scheduledJobCoordinator.run(JOB_NAME, this::refreshInternal);
    }

    void refreshInternal() {
        List<String> symbols = modelProperties.getSymbols() == null ? List.of() : modelProperties.getSymbols();
        if (symbols.isEmpty()) {
            latestSnapshots.set(Map.of());
            return;
        }
        int recentHours = sanitizeRecentHours(gateLookbackHours);
        int scorecardLimit = sanitizeScorecardLimit(gateScorecardLimit);
        Map<String, ModelGateSnapshot> nextSnapshots = new LinkedHashMap<>();
        Map<String, ModelGateSnapshot> previousSnapshots = latestSnapshots.get();
        for (String symbol : symbols) {
            if (symbol == null || symbol.isBlank()) {
                continue;
            }
            ModelGateSnapshot snapshot = evaluateGate(symbol, recentHours, scorecardLimit);
            nextSnapshots.put(symbol, snapshot);
            redisTemplate.opsForValue().set(
                    GATE_REDIS_KEY_PREFIX + symbol,
                    snapshot.toMap(),
                    Math.max(5L, refreshIntervalMs / 1000L * 4L),
                    TimeUnit.SECONDS);
            persistAuditIfNeeded(previousSnapshots.get(symbol), snapshot);
        }
        latestSnapshots.set(Map.copyOf(nextSnapshots));
    }

    public ModelGateSnapshot getCurrentOrEvaluateGate(String symbol, int recentHours) {
        if (symbol == null || symbol.isBlank()) {
            return ModelGateSnapshot.empty(modelProperties.getBaselineModelName(), modelProperties.getCanaryModelName(),
                    sanitizeRecentHours(recentHours));
        }
        Map<String, ModelGateSnapshot> snapshots = latestSnapshots.get();
        ModelGateSnapshot cached = snapshots.get(symbol);
        if (cached != null && cached.recentHours() == sanitizeRecentHours(recentHours)) {
            return cached;
        }
        return evaluateGate(symbol, sanitizeRecentHours(recentHours), sanitizeScorecardLimit(gateScorecardLimit));
    }

    public List<Map<String, Object>> getRecentGateAudits(String symbol, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, Math.max(1, gateAuditLimit)));
        String safeSymbol = symbol == null ? "" : symbol.trim();
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            List<Object> rows = listOperations.range(GATE_AUDIT_REDIS_KEY, 0, safeLimit * 4L);
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            List<Map<String, Object>> results = new ArrayList<>();
            for (Object row : rows) {
                Map<String, Object> map = toMap(row);
                if (map.isEmpty()) {
                    continue;
                }
                String rowSymbol = stringValue(map.get("symbol"));
                if (!safeSymbol.isBlank() && !safeSymbol.equalsIgnoreCase(rowSymbol)) {
                    continue;
                }
                results.add(map);
                if (results.size() >= safeLimit) {
                    break;
                }
            }
            return results;
        } catch (Exception ex) {
            log.warn("Read model gate audit history failed: {}", ex.getMessage());
            return List.of();
        }
    }

    ModelGateSnapshot evaluateGate(String symbol, int recentHours, int scorecardLimit) {
        List<Map<String, Object>> scorecards = analysisService.getModelOutcomeScorecards(
                symbol,
                "",
                sanitizeRecentHours(recentHours),
                sanitizeScorecardLimit(scorecardLimit));
        Map<String, Object> recommendation = recommendationService.recommend(symbol, recentHours, scorecards);
        return buildSnapshot(symbol, recentHours, scorecards, recommendation);
    }

    private ModelGateSnapshot buildSnapshot(String symbol,
            int recentHours,
            List<Map<String, Object>> scorecards,
            Map<String, Object> recommendation) {
        List<Map<String, Object>> safeScorecards = scorecards == null ? List.of() : scorecards;
        Map<String, Object> safeRecommendation = recommendation == null ? Map.of() : recommendation;
        String baselineModelName = modelProperties.getBaselineModelName();
        String canaryModelName = modelProperties.getCanaryModelName();
        String recommendationStatus = stringValue(safeRecommendation.get("status"));
        String recommendedModel = stringValue(safeRecommendation.get("recommendedModel"));
        Map<String, Object> best = safeScorecards.isEmpty() ? Map.of() : safeScorecards.getFirst();
        List<String> reasons = toStringList(safeRecommendation.get("reasons"));

        String gateStatus = "NO_DATA";
        String gateAction = "HOLD_BASELINE";
        String selectedModel = baselineModelName;
        boolean switchAllowed = false;

        switch (recommendationStatus) {
            case "PROMOTE_CANARY" -> {
                selectedModel = recommendedModel.isBlank() ? canaryModelName : recommendedModel;
                gateStatus = "CANARY_PROMOTED";
                gateAction = "SWITCH_TO_CANARY";
                switchAllowed = true;
            }
            case "KEEP_CURRENT" -> {
                selectedModel = recommendedModel.isBlank() ? baselineModelName : recommendedModel;
                gateStatus = "FOLLOW_RECOMMENDATION";
                gateAction = "FOLLOW_RECOMMENDATION";
                switchAllowed = true;
            }
            case "KEEP_BASELINE" -> {
                selectedModel = baselineModelName;
                gateStatus = "BASELINE_LOCKED";
                gateAction = "KEEP_BASELINE";
                switchAllowed = true;
            }
            case "OBSERVE_CANARY" -> {
                selectedModel = baselineModelName;
                gateStatus = "CANARY_OBSERVE";
                gateAction = "HOLD_BASELINE";
                switchAllowed = false;
            }
            case "OBSERVE_BEST" -> {
                selectedModel = baselineModelName;
                gateStatus = "MANUAL_REVIEW";
                gateAction = "HOLD_BASELINE";
                switchAllowed = false;
            }
            default -> {
                selectedModel = baselineModelName;
                gateStatus = "NO_DATA";
                gateAction = "HOLD_BASELINE";
                switchAllowed = false;
            }
        }

        long sampleCount = toLong(best.get("sample_count"));
        double hitRate = toDouble(best.get("hit_rate"));
        double avgAlignedReturnBps = toDouble(best.get("avg_aligned_return_bps"));
        long updatedAt = System.currentTimeMillis();

        return new ModelGateSnapshot(
                symbol,
                recentHours,
                baselineModelName,
                canaryModelName,
                recommendationStatus,
                recommendedModel,
                selectedModel,
                gateStatus,
                gateAction,
                switchAllowed,
                sampleCount,
                hitRate,
                avgAlignedReturnBps,
                reasons,
                best,
                updatedAt);
    }

    private void persistAuditIfNeeded(ModelGateSnapshot previous, ModelGateSnapshot current) {
        if (!requiresAudit(previous, current)) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("symbol", current.symbol());
        payload.put("changeType", deriveChangeType(previous, current));
        payload.put("gateStatus", current.gateStatus());
        payload.put("gateAction", current.gateAction());
        payload.put("selectedModel", current.selectedModel());
        payload.put("recommendedModel", current.recommendedModel());
        payload.put("switchAllowed", current.switchAllowed());
        payload.put("recommendationStatus", current.recommendationStatus());
        payload.put("sampleCount", current.sampleCount());
        payload.put("hitRate", current.hitRate());
        payload.put("avgAlignedReturnBps", current.avgAlignedReturnBps());
        payload.put("reasons", current.reasons());
        payload.put("updatedAt", current.updatedAt());
        try {
            ListOperations<String, Object> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(GATE_AUDIT_REDIS_KEY, payload);
            listOperations.trim(GATE_AUDIT_REDIS_KEY, 0, Math.max(0, gateAuditLimit - 1));
            redisTemplate.expire(GATE_AUDIT_REDIS_KEY, 7, TimeUnit.DAYS);
        } catch (Exception ex) {
            log.warn("Persist model gate audit failed: {}", ex.getMessage());
        }
    }

    private boolean requiresAudit(ModelGateSnapshot previous, ModelGateSnapshot current) {
        if (previous == null) {
            return current != null && !"NO_DATA".equalsIgnoreCase(current.gateStatus());
        }
        if (current == null) {
            return true;
        }
        return !stringValue(previous.gateStatus()).equalsIgnoreCase(stringValue(current.gateStatus()))
                || !stringValue(previous.selectedModel()).equalsIgnoreCase(stringValue(current.selectedModel()))
                || !stringValue(previous.recommendedModel()).equalsIgnoreCase(stringValue(current.recommendedModel()))
                || previous.switchAllowed() != current.switchAllowed();
    }

    private String deriveChangeType(ModelGateSnapshot previous, ModelGateSnapshot current) {
        if (previous == null) {
            return "ACTIVATED";
        }
        if (!stringValue(previous.selectedModel()).equalsIgnoreCase(stringValue(current.selectedModel()))) {
            return "MODEL_SWITCHED";
        }
        if (!stringValue(previous.gateStatus()).equalsIgnoreCase(stringValue(current.gateStatus()))) {
            return "STATUS_CHANGED";
        }
        return "UPDATED";
    }

    private int sanitizeRecentHours(int recentHours) {
        return Math.max(24, Math.min(recentHours <= 0 ? gateLookbackHours : recentHours, 24 * 30));
    }

    private int sanitizeScorecardLimit(int limit) {
        return Math.max(1, Math.min(limit <= 0 ? gateScorecardLimit : limit, 24));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object value) {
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

    @SuppressWarnings("unchecked")
    private List<String> toStringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> results = new ArrayList<>();
            for (Object item : list) {
                String normalized = stringValue(item);
                if (!normalized.isBlank()) {
                    results.add(normalized);
                }
            }
            return results;
        }
        return List.of();
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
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

    public record ModelGateSnapshot(
            String symbol,
            int recentHours,
            String baselineModelName,
            String canaryModelName,
            String recommendationStatus,
            String recommendedModel,
            String selectedModel,
            String gateStatus,
            String gateAction,
            boolean switchAllowed,
            long sampleCount,
            double hitRate,
            double avgAlignedReturnBps,
            List<String> reasons,
            Map<String, Object> best,
            long updatedAt) {

        static ModelGateSnapshot empty(String baselineModelName, String canaryModelName, int recentHours) {
            return new ModelGateSnapshot(
                    "",
                    recentHours,
                    baselineModelName,
                    canaryModelName,
                    "NO_DATA",
                    "",
                    baselineModelName,
                    "NO_DATA",
                    "HOLD_BASELINE",
                    false,
                    0L,
                    0.0d,
                    0.0d,
                    List.of("no-scorecard-data"),
                    Map.of(),
                    System.currentTimeMillis());
        }

        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("symbol", symbol);
            payload.put("recentHours", recentHours);
            payload.put("baselineModelName", baselineModelName);
            payload.put("canaryModelName", canaryModelName);
            payload.put("recommendationStatus", recommendationStatus);
            payload.put("recommendedModel", recommendedModel);
            payload.put("selectedModel", selectedModel);
            payload.put("gateStatus", gateStatus);
            payload.put("gateAction", gateAction);
            payload.put("switchAllowed", switchAllowed);
            payload.put("sampleCount", sampleCount);
            payload.put("hitRate", hitRate);
            payload.put("avgAlignedReturnBps", avgAlignedReturnBps);
            payload.put("reasons", reasons);
            payload.put("best", best);
            payload.put("updatedAt", updatedAt);
            return payload;
        }
    }
}
