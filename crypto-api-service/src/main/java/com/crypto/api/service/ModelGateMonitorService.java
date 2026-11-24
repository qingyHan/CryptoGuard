package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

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
    private static final Pattern ARTIFACT_DIGEST = Pattern.compile("[0-9a-fA-F]{64}");
    private final AnalysisService analysisService;
    private final ModelOutcomeRecommendationService recommendationService;
    private final ModelProperties modelProperties;
    private final ModelVersionRegistry modelVersionRegistry;
    private final StringRedisTemplate redisTemplate;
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

    @Autowired
    public ModelGateMonitorService(AnalysisService analysisService,
            ModelOutcomeRecommendationService recommendationService,
            ModelProperties modelProperties,
            ModelVersionRegistry modelVersionRegistry,
            StringRedisTemplate redisTemplate,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.analysisService = analysisService;
        this.recommendationService = recommendationService;
        this.modelProperties = modelProperties;
        this.modelVersionRegistry = modelVersionRegistry == null ? new ModelVersionRegistry(modelProperties) : modelVersionRegistry;
        this.redisTemplate = redisTemplate;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    public ModelGateMonitorService(AnalysisService analysisService,
            ModelOutcomeRecommendationService recommendationService,
            ModelProperties modelProperties,
            StringRedisTemplate redisTemplate,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this(analysisService, recommendationService, modelProperties,
                new ModelVersionRegistry(modelProperties), redisTemplate, scheduledJobCoordinator);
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
                    RedisKeys.buildModelGateCurrentKey(symbol),
                    JsonUtil.toJson(snapshot.toMap()),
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
        if (cached != null && cached.recentHours() == sanitizeRecentHours(recentHours)
                && hasCurrentVersion(cached)) {
            return cached;
        }
        return evaluateGate(symbol, sanitizeRecentHours(recentHours), sanitizeScorecardLimit(gateScorecardLimit));
    }

    private boolean hasCurrentVersion(ModelGateSnapshot snapshot) {
        Map<String, Object> best = snapshot.best();
        if (best.isEmpty()) {
            return true;
        }
        return com.crypto.api.dto.ModelOutcomePriceBasis.NEXT_OPEN.name().equals(stringValue(best.get("price_basis")))
                && modelVersionRegistry.modelVersion(stringValue(best.get("model_name")))
                .equals(stringValue(best.get("model_version")))
                && modelVersionRegistry.featureVersion(stringValue(best.get("timeframe")))
                .equals(stringValue(best.get("feature_version")));
    }

    public List<Map<String, Object>> getRecentGateAudits(String symbol, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, Math.max(1, gateAuditLimit)));
        String safeSymbol = symbol == null ? "" : symbol.trim();
        try {
            ListOperations<String, String> listOperations = redisTemplate.opsForList();
            List<String> rows = listOperations.range(RedisKeys.MODEL_GATE_AUDIT, 0, safeLimit * 4L);
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            List<Map<String, Object>> results = new ArrayList<>();
            for (String row : rows) {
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

    public ModelGovernanceSnapshot getCurrentOrEvaluateGovernance(String symbol, int recentHours) {
        int safeRecentHours = sanitizeRecentHours(recentHours);
        ModelGateSnapshot gate = getCurrentOrEvaluateGate(symbol, safeRecentHours);
        ModelVersionRegistry.RegistryReadiness registry = modelVersionRegistry.evaluateReadiness();
        ModelGovernanceCandidate champion = governanceCandidate(
                "champion",
                modelProperties.getBaselineModelName(),
                Math.max(0.0d, 1.0d - sanitizeCanaryRatio()),
                sameText(gate.selectedModel(), modelProperties.getBaselineModelName()));
        ModelGovernanceCandidate challenger = governanceCandidate(
                "challenger",
                modelProperties.getCanaryModelName(),
                sanitizeCanaryRatio(),
                sameText(gate.selectedModel(), modelProperties.getCanaryModelName()));
        ModelGovernanceDecision decision = buildGovernanceDecision(gate, registry, champion, challenger);
        boolean ready = registry.ready() && !decision.manualReviewRequired();
        return new ModelGovernanceSnapshot(
                symbol == null ? "" : symbol.trim(),
                safeRecentHours,
                ready,
                System.currentTimeMillis(),
                registry,
                champion,
                challenger,
                sanitizeCanaryRatio(),
                gate,
                decision);
    }

    public ModelVersionRegistry.PhysicalRegistrySnapshot getPhysicalRegistrySnapshot(int auditLimit) {
        return modelVersionRegistry.physicalRegistrySnapshot(auditLimit);
    }

    public ModelVersionRegistry.PhysicalModelRegistryEntry registerModelArtifact(
            ModelVersionRegistry.ModelRegistryRegistration registration) {
        return modelVersionRegistry.registerModelArtifact(registration);
    }

    public ModelVersionRegistry.ModelRegistryTransitionResult approveModelArtifact(
            ModelVersionRegistry.ModelRegistryTransitionRequest request) {
        return modelVersionRegistry.approveModelArtifact(request);
    }

    public ModelVersionRegistry.ModelRegistryTransitionResult promoteModelArtifact(
            ModelVersionRegistry.ModelRegistryTransitionRequest request) {
        return modelVersionRegistry.promoteModelArtifact(request);
    }

    public ModelVersionRegistry.ModelRegistryTransitionResult rollbackModelArtifact(
            ModelVersionRegistry.ModelRegistryTransitionRequest request) {
        return modelVersionRegistry.rollbackModelArtifact(request);
    }

    ModelGateSnapshot evaluateGate(String symbol, int recentHours, int scorecardLimit) {
        List<Map<String, Object>> scorecards = analysisService.getModelOutcomeScorecards(
                symbol,
                "",
                sanitizeRecentHours(recentHours),
                sanitizeScorecardLimit(scorecardLimit), recommendationService.currentSignalVersions());
        Map<String, Object> recommendation = recommendationService.recommend(symbol, recentHours, scorecards);
        return buildSnapshot(symbol, recentHours, recommendation);
    }

    private ModelGateSnapshot buildSnapshot(String symbol,
            int recentHours,
            Map<String, Object> recommendation) {
        Map<String, Object> safeRecommendation = recommendation == null ? Map.of() : recommendation;
        String baselineModelName = modelProperties.getBaselineModelName();
        String canaryModelName = modelProperties.getCanaryModelName();
        String recommendationStatus = stringValue(safeRecommendation.get("status"));
        String recommendedModel = stringValue(safeRecommendation.get("recommendedModel"));
        Map<String, Object> best = toMap(safeRecommendation.get("best"));
        List<String> reasons = new ArrayList<>(toStringList(safeRecommendation.get("reasons")));
        boolean canaryArtifactReady = hasUsableArtifact(canaryModelName);

        String gateStatus = "NO_DATA";
        String gateAction = "HOLD_BASELINE";
        String selectedModel = baselineModelName;
        boolean switchAllowed = false;

        switch (recommendationStatus) {
            case "PROMOTE_CANARY" -> {
                String promoted = recommendedModel.isBlank() ? canaryModelName : recommendedModel;
                if (!sameText(promoted, canaryModelName)) {
                    selectedModel = baselineModelName;
                    gateStatus = "MODEL_BLOCKED";
                    gateAction = "HOLD_BASELINE";
                    switchAllowed = false;
                    reasons.add("recommendedModelUnsupported");
                } else if (!canaryArtifactReady) {
                    selectedModel = baselineModelName;
                    gateStatus = "CANARY_BLOCKED";
                    gateAction = "HOLD_BASELINE";
                    switchAllowed = false;
                    reasons.add("canaryArtifactUnavailable");
                } else {
                    selectedModel = recommendedModel.isBlank() ? canaryModelName : recommendedModel;
                    gateStatus = "CANARY_PROMOTED";
                    gateAction = "SWITCH_TO_CANARY";
                    switchAllowed = true;
                }
            }
            case "KEEP_CURRENT" -> {
                String recommended = recommendedModel.isBlank() ? baselineModelName : recommendedModel;
                if (!sameText(recommended, baselineModelName) && !sameText(recommended, canaryModelName)) {
                    selectedModel = baselineModelName;
                    gateStatus = "MODEL_BLOCKED";
                    gateAction = "HOLD_BASELINE";
                    switchAllowed = false;
                    reasons.add("recommendedModelUnsupported");
                } else if (sameText(recommended, canaryModelName) && !canaryArtifactReady) {
                    selectedModel = baselineModelName;
                    gateStatus = "CANARY_BLOCKED";
                    gateAction = "HOLD_BASELINE";
                    switchAllowed = false;
                    reasons.add("canaryArtifactUnavailable");
                } else {
                    selectedModel = recommended;
                    gateStatus = "FOLLOW_RECOMMENDATION";
                    gateAction = "FOLLOW_RECOMMENDATION";
                    switchAllowed = true;
                }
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
        // 无样本时命中率与平均收益未知，不以 0 代替（FR-05）。
        Double hitRate = sampleCount > 0 ? toDouble(best.get("hit_rate")) : null;
        Double avgAlignedReturnBps = sampleCount > 0 ? toDouble(best.get("avg_aligned_return_bps")) : null;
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

    private boolean hasUsableArtifact(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return false;
        }
        String digest = modelVersionRegistry.artifactSha256(modelName);
        return digest != null
                && ARTIFACT_DIGEST.matcher(digest.trim()).matches()
                && !digest.trim().matches("0{64}");
    }

    private ModelGovernanceCandidate governanceCandidate(String role,
            String modelName,
            double trafficRatio,
            boolean active) {
        String safeModelName = stringValue(modelName);
        return new ModelGovernanceCandidate(
                role,
                safeModelName,
                modelVersionRegistry.modelVersion(safeModelName),
                modelVersionRegistry.trainingWindow(safeModelName),
                trafficRatio,
                active);
    }

    private ModelGovernanceDecision buildGovernanceDecision(ModelGateSnapshot gate,
            ModelVersionRegistry.RegistryReadiness registry,
            ModelGovernanceCandidate champion,
            ModelGovernanceCandidate challenger) {
        List<String> reasons = new ArrayList<>();
        if (registry != null && registry.reasons() != null) {
            reasons.addAll(registry.reasons());
        }
        if (gate != null && gate.reasons() != null) {
            reasons.addAll(gate.reasons());
        }

        String status = "HOLD_CHAMPION";
        String action = "KEEP_CHAMPION_ACTIVE";
        String selectedModel = champion.modelName();
        String effectiveChampionModel = champion.modelName();
        boolean challengerEligible = false;
        boolean rollbackRecommended = false;
        boolean manualReviewRequired = false;
        boolean automatedDecisionReady = false;
        boolean switchAllowed = gate != null && gate.switchAllowed();

        String recommendationStatus = gate == null ? "" : stringValue(gate.recommendationStatus());
        switch (recommendationStatus) {
            case "PROMOTE_CANARY" -> {
                if (switchAllowed) {
                    status = "PROMOTE_CHALLENGER";
                    action = "SWITCH_CHAMPION_TO_CHALLENGER";
                    selectedModel = challenger.modelName();
                    effectiveChampionModel = challenger.modelName();
                    challengerEligible = true;
                    automatedDecisionReady = true;
                } else {
                    status = "HOLD_CHAMPION";
                    action = "KEEP_CHAMPION_ACTIVE";
                    reasons.add("gate-switch-not-allowed");
                    manualReviewRequired = true;
                }
            }
            case "KEEP_BASELINE" -> {
                status = "ROLLBACK_TO_CHAMPION";
                action = "KEEP_OR_RESTORE_CHAMPION";
                selectedModel = champion.modelName();
                effectiveChampionModel = champion.modelName();
                rollbackRecommended = true;
                automatedDecisionReady = true;
            }
            case "KEEP_CURRENT" -> {
                status = "FOLLOW_SCORECARD";
                action = "FOLLOW_SELECTED_MODEL";
                selectedModel = gate == null ? champion.modelName() : gate.selectedModel();
                effectiveChampionModel = selectedModel;
                challengerEligible = sameText(selectedModel, challenger.modelName());
                automatedDecisionReady = true;
            }
            case "OBSERVE_CANARY" -> {
                status = "OBSERVE_CHALLENGER";
                action = "HOLD_CHAMPION_UNTIL_THRESHOLDS_PASS";
                selectedModel = champion.modelName();
                effectiveChampionModel = champion.modelName();
            }
            case "OBSERVE_BEST" -> {
                status = "MANUAL_REVIEW";
                action = "REQUIRE_MODEL_OWNER_REVIEW";
                selectedModel = champion.modelName();
                effectiveChampionModel = champion.modelName();
                manualReviewRequired = true;
            }
            default -> {
                status = "NO_OUTCOME_DATA";
                action = "WAIT_FOR_SCORECARD";
                reasons.add("scorecard-not-ready");
            }
        }

        if (registry == null || !registry.ready()) {
            manualReviewRequired = true;
            automatedDecisionReady = false;
        }

        return new ModelGovernanceDecision(
                status,
                action,
                selectedModel,
                champion.modelName(),
                challenger.modelName(),
                effectiveChampionModel,
                challengerEligible,
                switchAllowed,
                rollbackRecommended,
                manualReviewRequired,
                automatedDecisionReady,
                reasons.stream().filter(reason -> reason != null && !reason.isBlank()).distinct().toList());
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
            ListOperations<String, String> listOperations = redisTemplate.opsForList();
            listOperations.leftPush(RedisKeys.MODEL_GATE_AUDIT, JsonUtil.toJson(payload));
            listOperations.trim(RedisKeys.MODEL_GATE_AUDIT, 0, Math.max(0, gateAuditLimit - 1));
            redisTemplate.expire(RedisKeys.MODEL_GATE_AUDIT, 7, TimeUnit.DAYS);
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

    private double sanitizeCanaryRatio() {
        double ratio = modelProperties.getCanaryRatio();
        if (Double.isNaN(ratio)) {
            return 0.0d;
        }
        return Math.max(0.0d, Math.min(ratio, 1.0d));
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof String json && !json.isBlank()) {
            return JsonUtil.fromJsonToMap(json);
        }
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

    private boolean sameText(Object left, Object right) {
        return stringValue(left).equalsIgnoreCase(stringValue(right));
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
            Double hitRate,
            Double avgAlignedReturnBps,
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
                    null,
                    null,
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

    public record ModelGovernanceSnapshot(
            String symbol,
            int recentHours,
            boolean ready,
            long evaluatedAt,
            ModelVersionRegistry.RegistryReadiness registry,
            ModelGovernanceCandidate champion,
            ModelGovernanceCandidate challenger,
            double canaryRatio,
            ModelGateSnapshot gate,
            ModelGovernanceDecision decision
    ) {}

    public record ModelGovernanceCandidate(
            String role,
            String modelName,
            String modelVersion,
            String trainingWindow,
            double trafficRatio,
            boolean active
    ) {}

    public record ModelGovernanceDecision(
            String status,
            String action,
            String selectedModel,
            String registeredChampionModel,
            String challengerModel,
            String effectiveChampionModel,
            boolean challengerEligible,
            boolean switchAllowed,
            boolean rollbackRecommended,
            boolean manualReviewRequired,
            boolean automatedDecisionReady,
            List<String> reasons
    ) {}
}
