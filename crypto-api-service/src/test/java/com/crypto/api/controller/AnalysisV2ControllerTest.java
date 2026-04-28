package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnalysisV2ControllerTest {

    @Test
    void attributionShouldThrowNotFoundWhenRunIsMissing() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);
        when(persistenceService.canAccessRun("missing-run")).thenReturn(false);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> controller.attribution("missing-run"));

        assertEquals(40002, exception.getBizCode());
        assertEquals("run not found: missing-run", exception.getMessage());
    }

    @Test
    void qualityReportShouldExposeAveragesAndLatestSnapshots() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);
        when(dqIncidentMonitorService.getCurrentSnapshot()).thenReturn(new DqIncidentMonitorService.DqIncidentSnapshot(
                "WATCH", true, "MEDIUM", "quarantineWarning=7/5", 15, 5L, 20L, 7L,
                2L, 1L, null, 0.42d, 0.12d, "DEGRADED", 0.76d, 0.666d, 9, 1, 10,
                "LOW_DQ_SCORE", 5L, "OKX", 4L, List.of(), List.of(), List.of("quarantineWarning=7/5"),
                1_713_600_000_000L));
        when(dqIncidentMonitorService.getCurrentManualOverride()).thenReturn(
                DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("auto-only"));
        when(dqIncidentMonitorService.getRecentManualOverrideAudits(10)).thenReturn(List.of());
        when(dqIncidentMonitorService.getCurrentAcknowledgement()).thenReturn(
                DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("pending-ack"));
        when(dqIncidentMonitorService.getRecentAcknowledgementAudits(10)).thenReturn(List.of());
        when(dqIncidentMonitorService.getRecentRemediationAudits(10)).thenReturn(List.of());
        when(dqIncidentMonitorService.getCurrentRemediationPlan()).thenReturn(new DqIncidentMonitorService.DqRemediationPlan(
                true, "SUPPRESS_SYMBOLS", "SYMBOL", "WATCH", "OKX", List.of("BTC-USDT"), false, false,
                "dqIncident=WATCH,exchange=OKX", "quarantineWarning=7/5", 7L, "LOW_DQ_SCORE",
                300_000L, 1_713_600_000_000L, 1_713_600_300_000L, List.of()));

        when(clickHouseRepository.queryDqMetrics(120)).thenReturn(List.of(
                Map.of(
                        "ts", "2026-04-20 12:00:00",
                        "avg_score", 0.97d,
                        "missing_rate", 0.01d,
                        "outlier_rate", 0.02d,
                        "coverage", 0.99d)));
        when(clickHouseRepository.querySourceHealthMetrics(120)).thenReturn(List.of(
                Map.of(
                        "ts", "2026-04-20 12:00:00",
                        "global_coverage", 0.92d,
                        "healthy_symbols", 9,
                        "degraded_symbols", 1,
                        "active_symbols", 10,
                        "status", "HEALTHY")));
        when(clickHouseRepository.queryDqQuarantineSummary(24)).thenReturn(Map.of(
                "total_quarantined", 12L,
                "quarantined_last_24h", 4L,
                "affected_symbols", 2L,
                "latest_quarantined_at", "2026-04-20 11:58:00"));
        when(clickHouseRepository.queryDqQuarantineReasonSummary(24, 5)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 3L)));

        ApiResponse<Map<String, Object>> response = controller.qualityReport(120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals(0.97d, (Double) data.get("avgDqScore"));
        assertEquals(0.01d, (Double) data.get("avgMissingRate"));
        assertEquals(0.02d, (Double) data.get("avgOutlierRate"));
        assertEquals(0.99d, (Double) data.get("avgCoverage"));
        assertEquals(0.92d, (Double) data.get("avgSourceCoverage"));

        Object latestSourceHealth = data.get("latestSourceHealth");
        assertInstanceOf(Map.class, latestSourceHealth);
        Map<?, ?> latestSourceMap = (Map<?, ?>) latestSourceHealth;
        assertEquals(1, ((Number) latestSourceMap.get("degraded_symbols")).intValue());
        assertEquals(10, ((Number) latestSourceMap.get("active_symbols")).intValue());
        assertInstanceOf(Map.class, data.get("quarantineSummary"));
        assertInstanceOf(List.class, data.get("quarantineReasons"));
        assertInstanceOf(DqIncidentMonitorService.DqIncidentSnapshot.class, data.get("incident"));
        assertInstanceOf(DqIncidentMonitorService.DqRemediationPlan.class, data.get("remediation"));
        assertInstanceOf(List.class, data.get("remediationHistory"));
    }

    @Test
    void modelOutcomesShouldExposeHitRateAndAlignedReturnSummary() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);

        when(analysisService.getModelSignalOutcomes("BTC-USDT", "stat-v1", 15, 120)).thenReturn(List.of(
                Map.of("outcome", "HIT", "return_bps", 24.5d, "aligned_return_bps", 24.5d),
                Map.of("outcome", "MISS", "return_bps", -10.0d, "aligned_return_bps", -10.0d),
                Map.of("outcome", "HIT", "return_bps", 12.0d, "aligned_return_bps", 12.0d)));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "stat-v1", "dl-v1", "KEEP_BASELINE", "stat-v1", "stat-v1",
                        "BASELINE_LOCKED", "KEEP_BASELINE", true, 24L, 62.5d, 11.8d,
                        List.of("baseline-still-best"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(List.of());

        ApiResponse<Map<String, Object>> response = controller.modelOutcomes("BTC-USDT", "stat-v1", 15, 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals(2L, data.get("hitCount"));
        assertEquals(1L, data.get("missCount"));
        assertEquals(0L, data.get("neutralCount"));
        assertEquals(66.66666666666666d, (Double) data.get("hitRate"));
        assertEquals(8.833333333333334d, (Double) data.get("avgReturnBps"));
        assertEquals(8.833333333333334d, (Double) data.get("avgAlignedReturnBps"));
        assertEquals(false, data.get("activePath"));
        assertEquals("COMPARE", data.get("pathType"));
    }

    @Test
    void modelOutcomesShouldUseActivePathWhenRequestedModelIsBlank() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);

        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "dl-v1", "horizon_minutes", 15, "hit_rate", 70.0d));
        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 24, 12)).thenReturn(scorecards);
        when(modelOutcomeRecommendationService.recommend("BTC-USDT", 24, scorecards)).thenReturn(Map.of(
                "status", "PROMOTE_CANARY",
                "recommendedModel", "dl-v1"));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                        "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 32L, 70.0d, 15.2d,
                        List.of("canary-outperforms-baseline"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(List.of());
        when(analysisService.getActiveModelSignalOutcomes("BTC-USDT", 15, 120)).thenReturn(List.of(
                Map.of("outcome", "HIT", "return_bps", 18.0d, "aligned_return_bps", 18.0d,
                        "gate_status", "CANARY_PROMOTED")));

        ApiResponse<Map<String, Object>> response = controller.modelOutcomes("BTC-USDT", "", 15, 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals(true, data.get("activePath"));
        assertEquals("ACTIVE", data.get("pathType"));
        assertEquals("dl-v1", data.get("effectiveModel"));
        verify(analysisService).getActiveModelSignalOutcomes("BTC-USDT", 15, 120);
        verify(analysisService, never()).getModelSignalOutcomes("BTC-USDT", "dl-v1", 15, 120);
    }

    @Test
    void modelSignalsShouldDefaultToActiveWritePathWhenRequestedModelIsBlank() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);

        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(List.of(
                Map.of("model_name", "stat-v1", "horizon_minutes", 15, "hit_rate", 62.5d)));
        when(modelOutcomeRecommendationService.recommend("BTC-USDT", 72, List.of(
                Map.of("model_name", "stat-v1", "horizon_minutes", 15, "hit_rate", 62.5d)))).thenReturn(Map.of(
                "status", "KEEP_BASELINE",
                "recommendedModel", "stat-v1"));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 72)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "KEEP_BASELINE", "stat-v1", "stat-v1",
                        "BASELINE_LOCKED", "KEEP_BASELINE", true, 24L, 62.5d, 11.8d,
                        List.of("baseline-still-best"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(List.of());
        when(analysisService.getActiveModelSignals("BTC-USDT", "1m", 120)).thenReturn(List.of(
                Map.of("model_name", "stat-v1", "signal", "BUY", "gate_status", "BASELINE_LOCKED")));

        ApiResponse<Map<String, Object>> response = controller.modelSignals("BTC-USDT", "", null, 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("stat-v1", data.get("model"));
        assertEquals("1m", data.get("timeframe"));
        assertEquals("stat-v1", data.get("effectiveModel"));
        assertEquals(true, data.get("activeWritePath"));
        assertInstanceOf(Map.class, data.get("recommendation"));
        assertInstanceOf(ModelGateMonitorService.ModelGateSnapshot.class, data.get("gate"));
        assertInstanceOf(List.class, data.get("items"));
    }

    @Test
    void modelOutcomeScorecardShouldExposeBestCandidateAndItems() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);
        when(modelOutcomeRecommendationService.recommend("BTC-USDT", 72, List.of(
                Map.of(
                        "model_name", "stat-v1",
                        "horizon_minutes", 15,
                        "sample_count", 24L,
                        "hit_rate", 62.5d,
                        "avg_aligned_return_bps", 11.8d),
                Map.of(
                        "model_name", "dl-v1",
                        "horizon_minutes", 30,
                        "sample_count", 20L,
                        "hit_rate", 58.0d,
                        "avg_aligned_return_bps", 9.6d)
        ))).thenReturn(Map.of(
                "status", "KEEP_BASELINE",
                "recommendedModel", "stat-v1"));

        when(analysisService.getModelOutcomeScorecards("BTC-USDT", "", 72, 12)).thenReturn(List.of(
                Map.of(
                        "model_name", "stat-v1",
                        "horizon_minutes", 15,
                        "sample_count", 24L,
                        "hit_rate", 62.5d,
                        "avg_aligned_return_bps", 11.8d),
                Map.of(
                        "model_name", "dl-v1",
                        "horizon_minutes", 30,
                        "sample_count", 20L,
                        "hit_rate", 58.0d,
                        "avg_aligned_return_bps", 9.6d)
        ));
        when(analysisService.getActiveModelOutcomeScorecards("BTC-USDT", 72, 12)).thenReturn(List.of(
                Map.of(
                        "model_name", "stat-v1",
                        "horizon_minutes", 15,
                        "sample_count", 18L,
                        "hit_rate", 66.0d,
                        "avg_aligned_return_bps", 13.2d)
        ));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 72)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "KEEP_BASELINE", "stat-v1", "stat-v1",
                        "BASELINE_LOCKED", "KEEP_BASELINE", true, 24L, 62.5d, 11.8d,
                        List.of("baseline-still-best"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(List.of(
                Map.of("changeType", "STATUS_CHANGED", "selectedModel", "stat-v1")));

        ApiResponse<Map<String, Object>> response = controller.modelOutcomeScorecard("BTC-USDT", "", null, 12);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("BTC-USDT", data.get("symbol"));
        assertEquals(72, data.get("recentHours"));
        assertInstanceOf(Map.class, data.get("best"));
        assertInstanceOf(Map.class, data.get("activeBest"));
        assertInstanceOf(Map.class, data.get("recommendation"));
        assertInstanceOf(ModelGateMonitorService.ModelGateSnapshot.class, data.get("gate"));
        assertInstanceOf(List.class, data.get("gateHistory"));
        assertInstanceOf(List.class, data.get("items"));
        assertInstanceOf(List.class, data.get("activeItems"));
        Map<?, ?> best = (Map<?, ?>) data.get("best");
        assertEquals("stat-v1", best.get("model_name"));
        assertEquals(15, best.get("horizon_minutes"));
        Map<?, ?> activeBest = (Map<?, ?>) data.get("activeBest");
        assertEquals(66.0d, activeBest.get("hit_rate"));
    }

    @Test
    void resolveGateLookbackHoursShouldConvertMinutesToHours() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);

        assertEquals(72, controller.resolveGateLookbackHours(null));
        assertEquals(24, controller.resolveGateLookbackHours(15));
        assertEquals(24, controller.resolveGateLookbackHours(60));
        assertEquals(24, controller.resolveGateLookbackHours(240));
        assertEquals(48, controller.resolveGateLookbackHours(1440));
        assertEquals(720, controller.resolveGateLookbackHours(30 * 24 * 60));
    }

    @Test
    void dqQuarantineShouldExposeItemsAndTopReasons() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);
        when(dqIncidentMonitorService.getCurrentSnapshot()).thenReturn(new DqIncidentMonitorService.DqIncidentSnapshot(
                "ALERT", true, "HIGH", "quarantineBurst=9/8", 15, 5L, 8L, 9L,
                2L, 2L, null, 0.31d, 0.11d, "DEGRADED", 0.72d, 0.666d, 8, 2, 10,
                "LOW_DQ_SCORE", 5L, "OKX", 6L, List.of(), List.of(), List.of("quarantineBurst=9/8"),
                1_713_600_100_000L));
        when(dqIncidentMonitorService.getCurrentManualOverride()).thenReturn(
                new DqIncidentMonitorService.DqManualOverrideSnapshot(
                        true, "PAUSE_EXCHANGE_AND_REDUCE_LOAD", "EXCHANGE", "OKX", List.of("BTC-USDT"),
                        true, true, "ops-amy", "manual containment", "INC-42", 1_713_600_100_000L, 1_713_600_400_000L));
        when(dqIncidentMonitorService.getRecentManualOverrideAudits(10)).thenReturn(List.of(
                Map.of("changeType", "MANUAL_APPLIED", "operator", "ops-amy")));
        when(dqIncidentMonitorService.getCurrentAcknowledgement()).thenReturn(
                new DqIncidentMonitorService.DqIncidentAcknowledgement(
                        true, "ops-bob", "triaged", "INC-43", "ALERT", "quarantineBurst=9/8",
                        1_713_600_100_000L, 1_713_600_400_000L));
        when(dqIncidentMonitorService.getRecentAcknowledgementAudits(10)).thenReturn(List.of(
                Map.of("changeType", "ACKNOWLEDGED", "operator", "ops-bob")));
        when(dqIncidentMonitorService.getRecentRemediationAudits(10)).thenReturn(List.of(
                Map.of("changeType", "ACTIVATED", "action", "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS")));
        when(dqIncidentMonitorService.getCurrentRemediationPlan()).thenReturn(new DqIncidentMonitorService.DqRemediationPlan(
                true, "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS", "SYMBOL", "ALERT", "OKX", List.of("BTC-USDT"), true, false,
                "dqIncident=ALERT,exchange=OKX", "quarantineBurst=9/8", 9L, "LOW_DQ_SCORE",
                300_000L, 1_713_600_100_000L, 1_713_600_400_000L, List.of()));

        when(analysisService.getDqQuarantineEvents("BTC-USDT", "OKX", "LOW_DQ_SCORE", 120)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "reason_code", "LOW_DQ_SCORE", "exchange", "OKX")));
        when(clickHouseRepository.queryDqQuarantineSummary(24)).thenReturn(Map.of("quarantined_last_24h", 7L));
        when(clickHouseRepository.queryDqQuarantineReasonSummary(24, 5)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 5L)));

        ApiResponse<Map<String, Object>> response = controller.dqQuarantine("BTC-USDT", "OKX", "LOW_DQ_SCORE", 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("BTC-USDT", data.get("symbol"));
        assertEquals("OKX", data.get("exchange"));
        assertEquals("LOW_DQ_SCORE", data.get("reasonCode"));
        assertInstanceOf(List.class, data.get("items"));
        assertInstanceOf(Map.class, data.get("summary"));
        assertInstanceOf(List.class, data.get("topReasons"));
        assertInstanceOf(DqIncidentMonitorService.DqIncidentSnapshot.class, data.get("incident"));
        assertInstanceOf(DqIncidentMonitorService.DqRemediationPlan.class, data.get("remediation"));
        assertInstanceOf(List.class, data.get("remediationHistory"));
    }

    @Test
    void modelGateShouldExposeSelectedModelAndHistory() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        DqIncidentMonitorService dqIncidentMonitorService = mock(DqIncidentMonitorService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisV2Controller controller = new AnalysisV2Controller(
                analysisService, backtestRunStore, persistenceService, clickHouseRepository,
                dqIncidentMonitorService, modelOutcomeRecommendationService, modelGateMonitorService);
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 72)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                        "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 36L, 68.0d, 15.2d,
                        List.of("canary-outperforms-baseline"), Map.of("model_name", "dl-v1"),
                        1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 10)).thenReturn(List.of(
                Map.of("changeType", "MODEL_SWITCHED", "selectedModel", "dl-v1")));

        ApiResponse<Map<String, Object>> response = controller.modelGate("BTC-USDT", 72);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertInstanceOf(ModelGateMonitorService.ModelGateSnapshot.class, data.get("gate"));
        assertInstanceOf(List.class, data.get("history"));
    }
}
