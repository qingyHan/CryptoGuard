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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ModelGateMonitorServiceTest {
    @Mock
    private AnalysisService analysisService;

    @Mock
    private ModelOutcomeRecommendationService recommendationService;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private ListOperations<String, String> listOperations;

    @Mock
    private ScheduledJobCoordinator scheduledJobCoordinator;

    @Test
    void evaluateGateShouldHoldBaselineWhenCanaryOnlyObserved() {
        ModelProperties modelProperties = new ModelProperties();

        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(List.of(
                Map.of("model_name", "dl-v1", "sample_count", 18L, "hit_rate", 54.0d, "avg_aligned_return_bps", 4.8d)));
        when(recommendationService.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "dl-v1", "sample_count", 18L, "hit_rate", 54.0d, "avg_aligned_return_bps", 4.8d))))
                .thenReturn(Map.of(
                        "status", "OBSERVE_CANARY",
                        "recommendedModel", "dl-v1",
                        "reason", "canary-best-but-promotion-threshold-not-met",
                        "reasons", List.of("sampleCount=18", "hitRate=54.0")));

        ModelGateMonitorService service = new ModelGateMonitorService(
                analysisService, recommendationService, modelProperties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "gateLookbackHours", 72);
        ReflectionTestUtils.setField(service, "gateScorecardLimit", 12);

        ModelGateMonitorService.ModelGateSnapshot snapshot = service.getCurrentOrEvaluateGate("BTC-USDT", 72);

        assertEquals("dl-v1", snapshot.recommendedModel());
        assertEquals("stat-v1", snapshot.selectedModel());
        assertEquals("CANARY_OBSERVE", snapshot.gateStatus());
        assertEquals("HOLD_BASELINE", snapshot.gateAction());
        assertFalse(snapshot.switchAllowed());
    }
    @Test
    void refreshInternalShouldPersistAuditWhenGateStateChanges() {
        ModelProperties modelProperties = new ModelProperties();
        modelProperties.setSymbols(List.of("BTC-USDT"));

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(List.of(
                Map.of("model_name", "stat-v1", "sample_count", 24L, "hit_rate", 62.5d, "avg_aligned_return_bps", 11.8d),
                Map.of("model_name", "dl-v1", "sample_count", 20L, "hit_rate", 58.0d, "avg_aligned_return_bps", 9.6d)));
        Map<String, Object> keepBaselineRecommendation = Map.of(
                "status", "KEEP_BASELINE",
                "recommendedModel", "stat-v1",
                "reason", "baseline-still-best",
                "reasons", List.of("bestModel=stat-v1"));
        Map<String, Object> promoteCanaryRecommendation = Map.of(
                "status", "PROMOTE_CANARY",
                "recommendedModel", "dl-v1",
                "reason", "canary-outperforms-baseline",
                "reasons", List.of("bestModel=dl-v1"));
        when(recommendationService.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "stat-v1", "sample_count", 24L, "hit_rate", 62.5d, "avg_aligned_return_bps", 11.8d),
                Map.of("model_name", "dl-v1", "sample_count", 20L, "hit_rate", 58.0d, "avg_aligned_return_bps", 9.6d))))
                .thenReturn(keepBaselineRecommendation)
                .thenReturn(promoteCanaryRecommendation);

        ModelGateMonitorService service = new ModelGateMonitorService(
                analysisService, recommendationService, modelProperties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "refreshEnabled", true);
        ReflectionTestUtils.setField(service, "gateLookbackHours", 72);
        ReflectionTestUtils.setField(service, "gateScorecardLimit", 12);
        ReflectionTestUtils.setField(service, "gateAuditLimit", 50);
        ReflectionTestUtils.setField(service, "refreshIntervalMs", 300_000L);

        service.refreshInternal();
        service.refreshInternal();

        verify(valueOperations, times(2)).set(eq("monitor:model:gate:current:BTC-USDT"),
                org.mockito.ArgumentMatchers.anyString(), eq(1200L), eq(java.util.concurrent.TimeUnit.SECONDS));
        verify(listOperations, times(2)).leftPush(eq("monitor:model:gate:audit"),
                org.mockito.ArgumentMatchers.anyString());
        assertTrue(service.getCurrentOrEvaluateGate("BTC-USDT", 72).switchAllowed());
        assertEquals("dl-v1", service.getCurrentOrEvaluateGate("BTC-USDT", 72).selectedModel());
    }

    @Test
    void getRecentGateAuditsShouldParseJsonListValues() {
        ModelProperties modelProperties = new ModelProperties();
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.range("monitor:model:gate:audit", 0, 20L)).thenReturn(List.of(
                JsonUtil.toJson(Map.of("symbol", "BTC-USDT", "gateStatus", "CANARY_OBSERVE")),
                JsonUtil.toJson(Map.of("symbol", "ETH-USDT", "gateStatus", "BASELINE_LOCKED"))));
        ModelGateMonitorService service = new ModelGateMonitorService(
                analysisService, recommendationService, modelProperties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "gateAuditLimit", 50);

        List<Map<String, Object>> results = service.getRecentGateAudits("BTC-USDT", 5);

        assertEquals(1, results.size());
        assertEquals("CANARY_OBSERVE", results.getFirst().get("gateStatus"));
    }
    @Test
    void governanceShouldPromoteChallengerWhenCanaryPassesOutcomeGate() {
        ModelProperties modelProperties = new ModelProperties();
        modelProperties.setCanaryRatio(0.25d);
        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "dl-v1", "sample_count", 36L, "hit_rate", 68.0d, "avg_aligned_return_bps", 15.2d),
                Map.of("model_name", "stat-v1", "sample_count", 40L, "hit_rate", 60.0d, "avg_aligned_return_bps", 8.0d));
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(scorecards);
        when(recommendationService.recommend("BTC-USDT", 72, scorecards)).thenReturn(Map.of(
                "status", "PROMOTE_CANARY",
                "recommendedModel", "dl-v1",
                "reasons", List.of("canary-outperforms-baseline")));

        ModelGateMonitorService service = new ModelGateMonitorService(
                analysisService, recommendationService, modelProperties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "gateLookbackHours", 72);
        ReflectionTestUtils.setField(service, "gateScorecardLimit", 12);

        ModelGateMonitorService.ModelGovernanceSnapshot governance =
                service.getCurrentOrEvaluateGovernance("BTC-USDT", 72);

        assertTrue(governance.ready());
        assertEquals(0.25d, governance.canaryRatio());
        assertEquals("champion", governance.champion().role());
        assertEquals("challenger", governance.challenger().role());
        assertEquals("PROMOTE_CHALLENGER", governance.decision().status());
        assertEquals("SWITCH_CHAMPION_TO_CHALLENGER", governance.decision().action());
        assertEquals("dl-v1", governance.decision().effectiveChampionModel());
        assertTrue(governance.decision().challengerEligible());
        assertTrue(governance.decision().automatedDecisionReady());
    }
    @Test
    void governanceShouldRollbackToChampionWhenBaselineRemainsBest() {
        ModelProperties modelProperties = new ModelProperties();
        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "stat-v1", "sample_count", 30L, "hit_rate", 63.0d, "avg_aligned_return_bps", 10.0d),
                Map.of("model_name", "dl-v1", "sample_count", 30L, "hit_rate", 49.0d, "avg_aligned_return_bps", -2.0d));
        when(analysisService.getModelOutcomeScorecards("ETH-USDT", "", 72, 12)).thenReturn(scorecards);
        when(recommendationService.recommend("ETH-USDT", 72, scorecards)).thenReturn(Map.of(
                "status", "KEEP_BASELINE",
                "recommendedModel", "stat-v1",
                "reasons", List.of("baseline-still-best")));

        ModelGateMonitorService service = new ModelGateMonitorService(
                analysisService, recommendationService, modelProperties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "gateLookbackHours", 72);
        ReflectionTestUtils.setField(service, "gateScorecardLimit", 12);

        ModelGateMonitorService.ModelGovernanceSnapshot governance =
                service.getCurrentOrEvaluateGovernance("ETH-USDT", 72);

        assertTrue(governance.ready());
        assertEquals("ROLLBACK_TO_CHAMPION", governance.decision().status());
        assertEquals("KEEP_OR_RESTORE_CHAMPION", governance.decision().action());
        assertEquals("stat-v1", governance.decision().effectiveChampionModel());
        assertTrue(governance.decision().rollbackRecommended());
        assertTrue(governance.decision().automatedDecisionReady());
    }
}
