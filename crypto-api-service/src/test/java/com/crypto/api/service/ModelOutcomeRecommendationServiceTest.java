package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelOutcomeRecommendationServiceTest {

    @Test
    void recommendShouldPromoteCanaryWhenOutcomeThresholdsPass() {
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(new ModelProperties());

        Map<String, Object> recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "dl-v1", "sample_count", 36L, "hit_rate", 68.0d,
                        "avg_aligned_return_bps", 15.2d),
                Map.of("model_name", "stat-v1", "sample_count", 40L, "hit_rate", 60.0d,
                        "avg_aligned_return_bps", 8.0d)));

        assertEquals("PROMOTE_CANARY", recommendation.get("status"));
        assertEquals("dl-v1", recommendation.get("recommendedModel"));
        assertEquals("canary-outperforms-baseline", recommendation.get("reason"));
    }

    @Test
    void recommendShouldObserveCanaryWhenBestButThresholdsDoNotPass() {
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(new ModelProperties());

        Map<String, Object> recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "dl-v1", "sample_count", 18L, "hit_rate", 54.0d,
                        "avg_aligned_return_bps", 4.8d),
                Map.of("model_name", "stat-v1", "sample_count", 40L, "hit_rate", 52.0d,
                        "avg_aligned_return_bps", 2.0d)));

        assertEquals("OBSERVE_CANARY", recommendation.get("status"));
        assertEquals("dl-v1", recommendation.get("recommendedModel"));
        assertEquals("canary-best-but-promotion-threshold-not-met", recommendation.get("reason"));
    }

    @Test
    void recommendShouldKeepBaselineWhenChampionStillBest() {
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(new ModelProperties());

        Map<String, Object> recommendation = service.recommend("ETH-USDT", 72, List.of(
                Map.of("model_name", "stat-v1", "sample_count", 30L, "hit_rate", 63.0d,
                        "avg_aligned_return_bps", 10.0d),
                Map.of("model_name", "dl-v1", "sample_count", 30L, "hit_rate", 49.0d,
                        "avg_aligned_return_bps", -2.0d)));

        assertEquals("KEEP_BASELINE", recommendation.get("status"));
        assertEquals("stat-v1", recommendation.get("recommendedModel"));
        assertEquals("baseline-still-best", recommendation.get("reason"));
    }
}
