package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ModelGateMonitorServiceTest {

    @Test
    void emptyGateReportsUnknownHitRateAndReturnInsteadOfZero() {
        Map<String, Object> payload = ModelGateMonitorService.ModelGateSnapshot
                .empty("rule-baseline", "linear-candidate", 72).toMap();

        assertEquals(0L, payload.get("sampleCount"));
        assertNull(payload.get("hitRate"));
        assertNull(payload.get("avgAlignedReturnBps"));
    }
    @Mock private AnalysisService analysisService;
    @Mock private ModelOutcomeRecommendationService recommendationService;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOperations;
    @Mock private ListOperations<String, String> listOperations;
    @Mock private ScheduledJobCoordinator scheduledJobCoordinator;

    @Test
    void gateHoldsBaselineWhenCandidateDoesNotMeetPromotionThreshold() {
        ModelProperties properties = properties();
        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "linear-candidate", "sample_count", 18L,
                        "hit_rate", 54.0d, "avg_aligned_return_bps", 4.8d));
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(scorecards);
        when(recommendationService.recommend("BTC-USDT", 72, scorecards)).thenReturn(Map.of(
                "status", "OBSERVE_CANARY", "recommendedModel", "linear-candidate",
                "reason", "canary-best-but-promotion-threshold-not-met", "reasons", List.of("sampleCount=18")));

        ModelGateMonitorService service = newService(properties);
        ModelGateMonitorService.ModelGateSnapshot snapshot = service.getCurrentOrEvaluateGate("BTC-USDT", 72);

        assertEquals("linear-candidate", snapshot.recommendedModel());
        assertEquals("rule-baseline", snapshot.selectedModel());
        assertEquals("CANARY_OBSERVE", snapshot.gateStatus());
        assertEquals("HOLD_BASELINE", snapshot.gateAction());
        assertFalse(snapshot.switchAllowed());
    }

    @Test
    void refreshPersistsGateAuditAndSwitchesAfterPromotion() {
        ModelProperties properties = properties();
        properties.setSymbols(List.of("BTC-USDT"));
        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "rule-baseline", "sample_count", 24L, "hit_rate", 62.5d,
                        "avg_aligned_return_bps", 11.8d),
                Map.of("model_name", "linear-candidate", "sample_count", 20L, "hit_rate", 58.0d,
                        "avg_aligned_return_bps", 9.6d));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(scorecards);
        when(recommendationService.recommend("BTC-USDT", 72, scorecards))
                .thenReturn(Map.of("status", "KEEP_BASELINE", "recommendedModel", "rule-baseline",
                        "reason", "baseline-still-best", "reasons", List.of("bestModel=rule-baseline")))
                .thenReturn(Map.of("status", "PROMOTE_CANARY", "recommendedModel", "linear-candidate",
                        "reason", "canary-outperforms-baseline", "reasons", List.of("bestModel=linear-candidate")));

        ModelGateMonitorService service = newService(properties);
        ReflectionTestUtils.setField(service, "refreshEnabled", true);
        ReflectionTestUtils.setField(service, "refreshIntervalMs", 300_000L);
        service.refreshInternal();
        service.refreshInternal();

        verify(valueOperations, times(2)).set(eq("monitor:model:gate:current:BTC-USDT"),
                org.mockito.ArgumentMatchers.anyString(), eq(1200L), eq(java.util.concurrent.TimeUnit.SECONDS));
        verify(listOperations, times(2)).leftPush(eq("monitor:model:gate:audit"),
                org.mockito.ArgumentMatchers.anyString());
        assertTrue(service.getCurrentOrEvaluateGate("BTC-USDT", 72).switchAllowed());
        assertEquals("linear-candidate", service.getCurrentOrEvaluateGate("BTC-USDT", 72).selectedModel());
    }

    @Test
    void recentAuditsFilterBySymbol() {
        ModelProperties properties = properties();
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.range("monitor:model:gate:audit", 0, 20L)).thenReturn(List.of(
                JsonUtil.toJson(Map.of("symbol", "BTC-USDT", "gateStatus", "CANARY_OBSERVE")),
                JsonUtil.toJson(Map.of("symbol", "ETH-USDT", "gateStatus", "BASELINE_LOCKED"))));

        ModelGateMonitorService service = newService(properties);
        List<Map<String, Object>> results = service.getRecentGateAudits("BTC-USDT", 5);

        assertEquals(1, results.size());
        assertEquals("CANARY_OBSERVE", results.getFirst().get("gateStatus"));
    }

    @Test
    void governancePromotesCandidateWhenOutcomeGatePasses() {
        ModelProperties properties = properties();
        properties.setCanaryRatio(0.25d);
        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "linear-candidate", "sample_count", 36L, "hit_rate", 68.0d,
                        "avg_aligned_return_bps", 15.2d),
                Map.of("model_name", "rule-baseline", "sample_count", 40L, "hit_rate", 60.0d,
                        "avg_aligned_return_bps", 8.0d));
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(scorecards);
        when(recommendationService.recommend("BTC-USDT", 72, scorecards)).thenReturn(Map.of(
                "status", "PROMOTE_CANARY", "recommendedModel", "linear-candidate",
                "reasons", List.of("canary-outperforms-baseline")));

        ModelGovernanceSnapshotAssertions assertions = new ModelGovernanceSnapshotAssertions(newService(properties));
        assertions.assertPromotion();
    }

    @Test
    void gateBlocksCandidatePromotionWhenArtifactIdentityIsUnavailable() {
        ModelProperties properties = properties();
        properties.setCanaryArtifactSha256("0".repeat(64));
        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "linear-candidate", "sample_count", 36L,
                        "hit_rate", 68.0d, "avg_aligned_return_bps", 15.2d));
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(scorecards);
        when(recommendationService.recommend("BTC-USDT", 72, scorecards)).thenReturn(Map.of(
                "status", "PROMOTE_CANARY", "recommendedModel", "linear-candidate",
                "reasons", List.of("canary-outperforms-baseline")));

        ModelGateMonitorService.ModelGateSnapshot snapshot =
                newService(properties).getCurrentOrEvaluateGate("BTC-USDT", 72);

        assertEquals("rule-baseline", snapshot.selectedModel());
        assertEquals("CANARY_BLOCKED", snapshot.gateStatus());
        assertFalse(snapshot.switchAllowed());
        assertTrue(snapshot.reasons().contains("canaryArtifactUnavailable"));

        ModelGateMonitorService.ModelGovernanceSnapshot governance =
                newService(properties).getCurrentOrEvaluateGovernance("BTC-USDT", 72);
        assertEquals("HOLD_CHAMPION", governance.decision().status());
        assertEquals("KEEP_CHAMPION_ACTIVE", governance.decision().action());
        assertFalse(governance.decision().automatedDecisionReady());
        assertTrue(governance.decision().manualReviewRequired());
    }

    private ModelProperties properties() {
        ModelProperties properties = new ModelProperties();
        properties.setBaselineModelName("rule-baseline");
        properties.setCanaryModelName("linear-candidate");
        properties.setCanaryArtifactSha256("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        return properties;
    }

    private ModelGateMonitorService newService(ModelProperties properties) {
        ModelGateMonitorService service = new ModelGateMonitorService(analysisService, recommendationService,
                properties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "gateScorecardLimit", 12);
        ReflectionTestUtils.setField(service, "gateLookbackHours", 72);
        ReflectionTestUtils.setField(service, "gateAuditLimit", 50);
        return service;
    }

    private record ModelGovernanceSnapshotAssertions(ModelGateMonitorService service) {
        void assertPromotion() {
            ModelGateMonitorService.ModelGovernanceSnapshot governance =
                    service.getCurrentOrEvaluateGovernance("BTC-USDT", 72);
            assertTrue(governance.ready());
            assertEquals("PROMOTE_CHALLENGER", governance.decision().status());
            assertEquals("SWITCH_CHAMPION_TO_CHALLENGER", governance.decision().action());
            assertEquals("linear-candidate", governance.decision().effectiveChampionModel());
            assertTrue(governance.decision().challengerEligible());
            assertTrue(governance.decision().automatedDecisionReady());
        }
    }
}
