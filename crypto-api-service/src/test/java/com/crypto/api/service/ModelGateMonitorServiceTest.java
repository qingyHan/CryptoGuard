package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelGateMonitorServiceTest {

    @SuppressWarnings("unchecked")
    @Test
    void evaluateGateShouldHoldBaselineWhenCanaryOnlyObserved() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ModelOutcomeRecommendationService recommendationService = mock(ModelOutcomeRecommendationService.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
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

    @SuppressWarnings("unchecked")
    @Test
    void refreshInternalShouldPersistAuditWhenGateStateChanges() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ModelOutcomeRecommendationService recommendationService = mock(ModelOutcomeRecommendationService.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        ModelProperties modelProperties = new ModelProperties();
        modelProperties.setSymbols(List.of("BTC-USDT"));

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(List.of(
                Map.of("model_name", "stat-v1", "sample_count", 24L, "hit_rate", 62.5d, "avg_aligned_return_bps", 11.8d),
                Map.of("model_name", "dl-v1", "sample_count", 20L, "hit_rate", 58.0d, "avg_aligned_return_bps", 9.6d)));
        when(recommendationService.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "stat-v1", "sample_count", 24L, "hit_rate", 62.5d, "avg_aligned_return_bps", 11.8d),
                Map.of("model_name", "dl-v1", "sample_count", 20L, "hit_rate", 58.0d, "avg_aligned_return_bps", 9.6d))))
                .thenReturn(
                        Map.of(
                                "status", "KEEP_BASELINE",
                                "recommendedModel", "stat-v1",
                                "reason", "baseline-still-best",
                                "reasons", List.of("bestModel=stat-v1")),
                        Map.of(
                                "status", "PROMOTE_CANARY",
                                "recommendedModel", "dl-v1",
                                "reason", "canary-outperforms-baseline",
                                "reasons", List.of("bestModel=dl-v1")));

        ModelGateMonitorService service = new ModelGateMonitorService(
                analysisService, recommendationService, modelProperties, redisTemplate, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "refreshEnabled", true);
        ReflectionTestUtils.setField(service, "gateLookbackHours", 72);
        ReflectionTestUtils.setField(service, "gateScorecardLimit", 12);
        ReflectionTestUtils.setField(service, "gateAuditLimit", 50);
        ReflectionTestUtils.setField(service, "refreshIntervalMs", 300_000L);

        service.refreshInternal();
        service.refreshInternal();

        verify(valueOperations, times(2)).set(eq("monitor:model:gate:current:BTC-USDT"), any(Map.class), eq(1200L), eq(java.util.concurrent.TimeUnit.SECONDS));
        verify(listOperations, times(2)).leftPush(eq("monitor:model:gate:audit"), any(Map.class));
        assertTrue(service.getCurrentOrEvaluateGate("BTC-USDT", 72).switchAllowed());
        assertEquals("dl-v1", service.getCurrentOrEvaluateGate("BTC-USDT", 72).selectedModel());
    }
}
