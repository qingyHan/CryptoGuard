package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelOutcomePriceBasis;
import com.crypto.api.repository.FeatureModelRepository.SignalVersion;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 基于信号后验评分卡给出当前模型选择建议。
 *
 * <p>这是 outcome-driven gating 的基线版本，只输出 recommendation，
 * 不直接切换线上推理链路。</p>
 */
@Service
public class ModelOutcomeRecommendationService {

    private static final int MIN_PROMOTION_SAMPLE_COUNT = 20;
    private static final double MIN_PROMOTION_HIT_RATE = 55.0d;
    private static final double MIN_PROMOTION_ALIGNED_RETURN_BPS = 5.0d;
    private static final double PROMOTION_MARGIN_BPS = 3.0d;

    private final ModelProperties modelProperties;
    private final ModelVersionRegistry versionRegistry;

    public ModelOutcomeRecommendationService(ModelProperties modelProperties) {
        this(modelProperties, new ModelVersionRegistry(modelProperties));
    }

    @Autowired
    public ModelOutcomeRecommendationService(ModelProperties modelProperties, ModelVersionRegistry versionRegistry) {
        this.modelProperties = modelProperties;
        this.versionRegistry = versionRegistry;
    }

    public List<SignalVersion> currentSignalVersions() {
        if (modelProperties.getFeatureTimeframes() == null) {
            return List.of();
        }
        var result = new java.util.ArrayList<SignalVersion>();
        for (String name : Stream.of(modelProperties.getBaselineModelName(),
                modelProperties.getCanaryModelName()).filter(java.util.Objects::nonNull).distinct().toList()) {
            String version = versionRegistry.modelVersion(name);
            for (String timeframe : modelProperties.getFeatureTimeframes().stream()
                    .filter(java.util.Objects::nonNull).distinct().toList()) {
                result.add(new SignalVersion(name, timeframe, version, versionRegistry.featureVersion(timeframe)));
            }
        }
        return List.copyOf(result);
    }

    public Map<String, Object> recommend(String symbol, int recentHours, List<Map<String, Object>> scorecards) {
        Map<String, String> currentVersions = new java.util.HashMap<>();
        List<Map<String, Object>> safeScorecards = scorecards == null ? List.of() : scorecards.stream()
                .filter(row -> row != null && !stringValue(row.get("model_name")).isBlank())
                .filter(row -> ModelOutcomePriceBasis.NEXT_OPEN.name().equals(stringValue(row.get("price_basis"))))
                .filter(row -> stringValue(row.get("model_version")).equals(currentVersions.computeIfAbsent(
                        stringValue(row.get("model_name")), versionRegistry::modelVersion)))
                .filter(row -> stringValue(row.get("feature_version")).equals(
                        versionRegistry.featureVersion(stringValue(row.get("timeframe")))))
                .toList();
        Map<String, Object> baseline = findByModelName(safeScorecards, modelProperties.getBaselineModelName());
        Map<String, Object> canary = findByModelName(safeScorecards, modelProperties.getCanaryModelName());
        Map<String, Object> best = safeScorecards.isEmpty() ? Map.of() : safeScorecards.getFirst();

        String status = "NO_DATA";
        String recommendedModel = "";
        String reason = "no-scorecard-data";
        List<String> reasons = new java.util.ArrayList<>();

        if (!best.isEmpty()) {
            recommendedModel = stringValue(best.get("model_name"));
            status = "KEEP_CURRENT";
            reason = "best-scorecard=" + recommendedModel;
            reasons.add(reason);

            long bestSampleCount = toLong(best.get("sample_count"));
            double bestHitRate = toDouble(best.get("hit_rate"));
            double bestAlignedReturnBps = toDouble(best.get("avg_aligned_return_bps"));

            if (recommendedModel.equals(modelProperties.getCanaryModelName()) && !baseline.isEmpty()) {
                double baselineAlignedReturnBps = toDouble(baseline.get("avg_aligned_return_bps"));
                ModelProperties.OutcomeThreshold outcome = modelProperties.getOutcome();
                int minSamples = outcome == null || outcome.getMinPromotionSampleCount() <= 0
                        ? MIN_PROMOTION_SAMPLE_COUNT : outcome.getMinPromotionSampleCount();
                double minHitRate = outcome == null || !Double.isFinite(outcome.getMinPromotionHitRate())
                        || outcome.getMinPromotionHitRate() <= 0.0d
                        ? MIN_PROMOTION_HIT_RATE : outcome.getMinPromotionHitRate();
                double minAlignedReturnBps = outcome == null || !Double.isFinite(outcome.getMinPromotionAlignedReturnBps())
                        ? MIN_PROMOTION_ALIGNED_RETURN_BPS : outcome.getMinPromotionAlignedReturnBps();
                double marginBps = outcome == null || !Double.isFinite(outcome.getPromotionMarginBps())
                        || outcome.getPromotionMarginBps() < 0.0d
                        ? PROMOTION_MARGIN_BPS : outcome.getPromotionMarginBps();
                if (bestSampleCount >= minSamples
                        && bestHitRate >= minHitRate
                        && bestAlignedReturnBps >= minAlignedReturnBps
                        && bestAlignedReturnBps >= baselineAlignedReturnBps + marginBps) {
                    status = "PROMOTE_CANARY";
                    reason = "canary-outperforms-baseline";
                    reasons.clear();
                    reasons.add("bestModel=" + recommendedModel);
                    reasons.add("canaryAlignedReturnBps=" + bestAlignedReturnBps);
                    reasons.add("baselineAlignedReturnBps=" + baselineAlignedReturnBps);
                    reasons.add("sampleCount=" + bestSampleCount);
                    reasons.add("hitRate=" + bestHitRate);
                } else {
                    status = "OBSERVE_CANARY";
                    reason = "canary-best-but-promotion-threshold-not-met";
                    reasons.add("sampleCount=" + bestSampleCount);
                    reasons.add("hitRate=" + bestHitRate);
                    reasons.add("alignedReturnBps=" + bestAlignedReturnBps);
                }
            } else if (recommendedModel.equals(modelProperties.getBaselineModelName())) {
                status = "KEEP_BASELINE";
                reason = "baseline-still-best";
                reasons.clear();
                reasons.add("bestModel=" + recommendedModel);
                reasons.add("alignedReturnBps=" + bestAlignedReturnBps);
                reasons.add("hitRate=" + bestHitRate);
                reasons.add("sampleCount=" + bestSampleCount);
            } else if (!recommendedModel.isBlank()) {
                status = "OBSERVE_BEST";
                reason = "non-canonical-best-model";
                reasons.add("bestModel=" + recommendedModel);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("symbol", symbol);
        payload.put("recentHours", recentHours);
        payload.put("status", status);
        payload.put("recommendedModel", recommendedModel);
        payload.put("baselineModelName", modelProperties.getBaselineModelName());
        payload.put("canaryModelName", modelProperties.getCanaryModelName());
        payload.put("reason", reason);
        payload.put("reasons", reasons);
        payload.put("best", best);
        payload.put("baseline", baseline);
        payload.put("canary", canary);
        return payload;
    }

    private Map<String, Object> findByModelName(List<Map<String, Object>> rows, String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return Map.of();
        }
        return rows.stream()
                .filter(row -> modelName.equalsIgnoreCase(stringValue(row.get("model_name"))))
                .findFirst()
                .orElse(Map.of());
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
}
