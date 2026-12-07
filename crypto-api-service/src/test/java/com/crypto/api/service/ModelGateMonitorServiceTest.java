package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.AuditHistory;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;
import java.time.Clock;
import com.crypto.api.exception.ClickHouseQueryException;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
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
        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(scorecards);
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
        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(scorecards);
        when(recommendationService.recommend("BTC-USDT", 72, scorecards))
                .thenReturn(Map.of("status", "KEEP_BASELINE", "recommendedModel", "rule-baseline",
                        "reason", "baseline-still-best", "reasons", List.of("bestModel=rule-baseline")))
                .thenReturn(Map.of("status", "PROMOTE_CANARY", "recommendedModel", "linear-candidate",
                        "reason", "canary-outperforms-baseline", "reasons", List.of("bestModel=linear-candidate")));

        ModelGateMonitorService service = newService(properties);
        properties.getGate().setRefreshEnabled(true);
        properties.getGate().setRefreshIntervalMs(300_000L);
        service.refreshInternal();
        service.refreshInternal();

        verify(valueOperations, times(2)).set(eq("monitor:model:gate:current:BTC-USDT"),
                org.mockito.ArgumentMatchers.anyString(), eq(300_000L), eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(listOperations, times(2)).leftPush(eq("monitor:model:gate:audit"),
                org.mockito.ArgumentMatchers.anyString());
        assertTrue(service.getCurrentOrEvaluateGate("BTC-USDT", 72).switchAllowed());
        assertEquals("linear-candidate", service.getCurrentOrEvaluateGate("BTC-USDT", 72).selectedModel());
    }

    @Test
    void recentAuditsFilterBySymbol() {
        ModelProperties properties = properties();
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        String otherSymbol = JsonUtil.toJson(Map.of("symbol", "ETH-USDT", "gateStatus", "BASELINE_LOCKED"));
        when(listOperations.range("monitor:model:gate:audit", 0, 49L)).thenReturn(List.of(
                otherSymbol, otherSymbol, otherSymbol, otherSymbol, otherSymbol, otherSymbol,
                JsonUtil.toJson(Map.of("symbol", "BTC-USDT", "gateStatus", "CANARY_OBSERVE")),
                JsonUtil.toJson(Map.of("symbol", "BTC-USDT", "gateStatus", "BASELINE_LOCKED"))));

        ModelGateMonitorService service = newService(properties);
        AuditHistory<Map<String, Object>> history = service.getRecentGateAudits("BTC-USDT", 1);
        assertEquals(AuditHistory.Status.AVAILABLE, history.status());
        List<Map<String, Object>> results = history.items();

        assertEquals(1, results.size());
        assertEquals("CANARY_OBSERVE", results.getFirst().get("gateStatus"));
    }

    @Test
    void recentAuditsDistinguishEmptyRedisHistoryFromUnavailableHistory() {
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        Map<String, Object> matching = Map.of("symbol", "BTC-USDT", "gateStatus", "CANARY_OBSERVE");
        when(listOperations.range("monitor:model:gate:audit", 0, 49L))
                .thenReturn(List.of())
                .thenThrow(new RedisConnectionFailureException("private Redis detail"))
                .thenReturn(List.of("{invalid audit"))
                .thenReturn(List.of("{invalid audit", JsonUtil.toJson(matching), "{}"));
        ModelGateMonitorService service = newService(properties());

        assertEquals(AuditHistory.observed(List.of()), service.getRecentGateAudits("BTC-USDT", 5));
        assertEquals(AuditHistory.unavailable(), service.getRecentGateAudits("BTC-USDT", 5));
        assertEquals(AuditHistory.unavailable(), service.getRecentGateAudits("BTC-USDT", 5));
        AuditHistory<Map<String, Object>> partial = service.getRecentGateAudits("BTC-USDT", 1);
        assertEquals(AuditHistory.Status.PARTIAL, partial.status());
        assertEquals(List.of(matching), partial.items());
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
        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(scorecards);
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
        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(scorecards);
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

    @Test
    void gateMetricsComeFromTheVersionSelectedByTheRecommendation() {
        var current = Map.<String, Object>of("model_name", "rule-baseline",
                "model_version", "current", "sample_count", 20L, "hit_rate", 60d,
                "avg_aligned_return_bps", 8d);
        var rows = List.of(Map.<String, Object>of("model_name", "linear-candidate",
                "model_version", "obsolete", "sample_count", 100L), current);
        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(rows);
        when(recommendationService.recommend("BTC-USDT", 72, rows)).thenReturn(Map.of(
                "status", "KEEP_BASELINE", "recommendedModel", "rule-baseline", "best", current));

        var gate = newService(properties()).getCurrentOrEvaluateGate("BTC-USDT", 72);

        assertEquals(20L, gate.sampleCount());
        assertEquals(60d, gate.hitRate());
        assertEquals("current", gate.best().get("model_version"));
    }

    @Test
    void cachedGateIsReevaluatedWhenItsModelVersionHasChanged() {
        ModelProperties properties = properties();
        properties.setSymbols(List.of("BTC-USDT"));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(analysisService.getModelOutcomeScorecards(eq("BTC-USDT"), eq(""), eq(72), eq(12),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of());
        var oldBest = Map.<String, Object>of("model_name", "rule-baseline", "model_version", "obsolete",
                "feature_version", "technical-1m", "timeframe", "1m");
        when(recommendationService.recommend("BTC-USDT", 72, List.of()))
                .thenReturn(Map.of("status", "KEEP_BASELINE", "best", oldBest))
                .thenReturn(Map.of("status", "NO_DATA"));
        var service = newService(properties);

        service.refreshInternal();
        var gate = service.getCurrentOrEvaluateGate("BTC-USDT", 72);

        assertEquals("NO_DATA", gate.gateStatus());
        verify(recommendationService, times(2)).recommend("BTC-USDT", 72, List.of());
    }

    @ParameterizedTest
    @ValueSource(longs = {-1L, 1000L})
    void expiredOrFutureCachedGateMustReevaluateAndExposeStorageFailure(long ageMs) {
        ModelProperties properties = properties();
        properties.setSymbols(List.of("BTC-USDT"));
        properties.getGate().setRefreshIntervalMs(1000L);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(analysisService.getModelOutcomeScorecards(eq("BTC-USDT"), eq(""), eq(72), eq(12),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of())
                .thenThrow(new ClickHouseQueryException("querySignalOutcomeScorecards",
                        new DataAccessResourceFailureException("unavailable")));
        when(recommendationService.recommend("BTC-USDT", 72, List.of())).thenReturn(Map.of("status", "NO_DATA"));
        Clock clock = mock(Clock.class);
        when(clock.millis()).thenReturn(1_000_000L);
        ModelGateMonitorService service = new ModelGateMonitorService(analysisService, recommendationService,
                properties, new ModelVersionRegistry(properties), redisTemplate, scheduledJobCoordinator, clock);
        service.refreshInternal();
        assertEquals("NO_DATA", service.getCurrentOrEvaluateGate("BTC-USDT", 72).gateStatus());

        when(clock.millis()).thenReturn(1_000_000L + ageMs);

        assertThrows(ClickHouseQueryException.class, () -> service.getCurrentOrEvaluateGate("BTC-USDT", 72));
        verify(analysisService, times(2)).getModelOutcomeScorecards(eq("BTC-USDT"), eq(""), eq(72), eq(12),
                org.mockito.ArgumentMatchers.anyList());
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
                properties, new ModelVersionRegistry(properties), redisTemplate, scheduledJobCoordinator);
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
