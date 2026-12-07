package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.repository.FeatureModelRepository.SignalVersion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelOutcomeRecommendationServiceTest {
    @Test
    void currentVersionsUseTheSameQualifiedCyclesAsFeaturePublication() {
        ModelProperties properties = properties();
        properties.setFeatureTimeframes(List.of(" 1m ", "4h", "1m", "15m"));
        var service = new ModelOutcomeRecommendationService(properties);

        assertEquals(List.of("1m", "15m"), service.currentSignalVersions().stream()
                .map(SignalVersion::timeframe).distinct().toList());
    }


    @Test
    void recommendShouldPromoteCanaryWhenOutcomeThresholdsPass() {
        ModelProperties properties = properties();
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(properties);

        Map<String, Object> recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "linear-candidate", "model_version", "linear-candidate-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "sample_count", 36L, "hit_rate", 68.0d,
                        "avg_aligned_return_bps", 15.2d),
                Map.of("model_name", "rule-baseline", "model_version", "rule-baseline-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "sample_count", 40L, "hit_rate", 60.0d,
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
                Map.of("model_name", "linear-candidate", "model_version", "linear-candidate-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "sample_count", 18L, "hit_rate", 54.0d,
                        "avg_aligned_return_bps", 4.8d),
                Map.of("model_name", "rule-baseline", "model_version", "rule-baseline-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "sample_count", 40L, "hit_rate", 52.0d,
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
                Map.of("model_name", "rule-baseline", "model_version", "rule-baseline-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "sample_count", 30L, "hit_rate", 63.0d,
                        "avg_aligned_return_bps", 10.0d),
                Map.of("model_name", "linear-candidate", "model_version", "linear-candidate-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "sample_count", 30L, "hit_rate", 49.0d,
                        "avg_aligned_return_bps", -2.0d)));

        assertEquals("KEEP_BASELINE", recommendation.get("status"));
        assertEquals("rule-baseline", recommendation.get("recommendedModel"));
        assertEquals("baseline-still-best", recommendation.get("reason"));
    }

    @Test
    void recommendationIgnoresAnOlderModelVersionEvenWhenItsScoreIsBest() {
        ModelProperties properties = properties();
        var service = new ModelOutcomeRecommendationService(properties);
        var recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "linear-candidate", "model_version", "old-candidate",
                        "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "timeframe", "1m",
                        "sample_count", 100L, "hit_rate", 99d, "avg_aligned_return_bps", 100d),
                Map.of("model_name", "rule-baseline", "model_version", "rule-baseline-version",
                        "feature_version", "technical-1m", "price_basis", "NEXT_OPEN", "timeframe", "1m",
                        "sample_count", 40L, "hit_rate", 60d, "avg_aligned_return_bps", 8d)));

        assertEquals("KEEP_BASELINE", recommendation.get("status"));
        assertEquals("rule-baseline", recommendation.get("recommendedModel"));
    }

    @Test
    void recommendationDoesNotMixLegacyPricesIntoCurrentPromotion() {
        var service = new ModelOutcomeRecommendationService(properties());
        var row = Map.<String, Object>of("model_name", "linear-candidate", "model_version", "linear-candidate-version",
                "feature_version", "technical-1m", "timeframe", "1m", "price_basis", "LEGACY_CLOSE",
                "sample_count", 1000L, "hit_rate", 99d, "avg_aligned_return_bps", 100d);
        assertEquals("NO_DATA", service.recommend("BTC-USDT", 72, List.of(row)).get("status"));
    }

    @Test
    void recommendationHonorsConfiguredOutcomePromotionThresholds() {
        ModelProperties properties = properties();
        properties.getOutcome().setMinPromotionSampleCount(50);
        properties.getOutcome().setMinPromotionHitRate(70.0d);
        properties.getOutcome().setMinPromotionAlignedReturnBps(20.0d);
        properties.getOutcome().setPromotionMarginBps(10.0d);
        ModelOutcomeRecommendationService service = new ModelOutcomeRecommendationService(properties);

        Map<String, Object> recommendation = service.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "linear-candidate", "model_version", "linear-candidate-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN",
                        "sample_count", 36L, "hit_rate", 68.0d, "avg_aligned_return_bps", 15.2d),
                Map.of("model_name", "rule-baseline", "model_version", "rule-baseline-version",
                        "timeframe", "1m", "feature_version", "technical-1m", "price_basis", "NEXT_OPEN",
                        "sample_count", 40L, "hit_rate", 60.0d, "avg_aligned_return_bps", 8.0d)));

        assertEquals("OBSERVE_CANARY", recommendation.get("status"));
        assertEquals("canary-best-but-promotion-threshold-not-met", recommendation.get("reason"));
    }

    private ModelProperties properties() {
        ModelProperties properties = new ModelProperties();
        properties.setBaselineModelName("rule-baseline");
        properties.setBaselineModelVersion("rule-baseline-version");
        properties.setCanaryModelName("linear-candidate");
        properties.setCanaryModelVersion("linear-candidate-version");
        return properties;
    }
}
