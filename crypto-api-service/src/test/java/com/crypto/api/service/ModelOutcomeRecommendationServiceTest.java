package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelOutcomeRecommendationServiceTest {

    @Test
    void recommendShouldPromoteCanaryWhenOutcomeThresholdsPass() {
        ModelProperties properties = properties();
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(properties);

        Map<String, Object> recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "linear-candidate", "sample_count", 36L, "hit_rate", 68.0d,
                        "avg_aligned_return_bps", 15.2d),
                Map.of("model_name", "rule-baseline", "sample_count", 40L, "hit_rate", 60.0d,
                        "avg_aligned_return_bps", 8.0d)));

        assertEquals("PROMOTE_CANARY", recommendation.get("status"));
        assertEquals("linear-candidate", recommendation.get("recommendedModel"));
        assertEquals("canary-outperforms-baseline", recommendation.get("reason"));
    }

    @Test
    void recommendShouldObserveCanaryWhenBestButThresholdsDoNotPass() {
        ModelProperties properties = properties();
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(properties);

        Map<String, Object> recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "linear-candidate", "sample_count", 18L, "hit_rate", 54.0d,
                        "avg_aligned_return_bps", 4.8d),
                Map.of("model_name", "rule-baseline", "sample_count", 40L, "hit_rate", 52.0d,
                        "avg_aligned_return_bps", 2.0d)));

        assertEquals("OBSERVE_CANARY", recommendation.get("status"));
        assertEquals("linear-candidate", recommendation.get("recommendedModel"));
        assertEquals("canary-best-but-promotion-threshold-not-met", recommendation.get("reason"));
    }

    @Test
    void recommendShouldKeepBaselineWhenChampionStillBest() {
        ModelProperties properties = properties();
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(properties);

        Map<String, Object> recommendation = service.recommend("ETH-USDT", 72, List.of(
                Map.of("model_name", "rule-baseline", "sample_count", 30L, "hit_rate", 63.0d,
                        "avg_aligned_return_bps", 10.0d),
                Map.of("model_name", "linear-candidate", "sample_count", 30L, "hit_rate", 49.0d,
                        "avg_aligned_return_bps", -2.0d)));

        assertEquals("KEEP_BASELINE", recommendation.get("status"));
        assertEquals("rule-baseline", recommendation.get("recommendedModel"));
        assertEquals("baseline-still-best", recommendation.get("reason"));
    }

    private ModelProperties properties() {
        ModelProperties properties = new ModelProperties();
        properties.setBaselineModelName("rule-baseline");
        properties.setCanaryModelName("linear-candidate");
        return properties;
    }
}
