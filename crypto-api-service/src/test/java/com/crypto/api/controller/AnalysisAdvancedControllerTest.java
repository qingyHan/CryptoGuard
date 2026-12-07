package com.crypto.api.controller;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.AuditHistory;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.ModelTrainingGovernanceService;
import com.crypto.api.service.ModelVersionRegistry;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnalysisAdvancedControllerTest {

    @Test
    void emptyDriftReportDoesNotInventMeasuredZero() {
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                mock(AnalysisService.class), mock(BacktestRunStore.class), mock(BacktestRunPersistenceService.class),
                mock(OnChainAnalyticsRepository.class), mock(ModelOutcomeRecommendationService.class), mock(ModelGateMonitorService.class),
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));

        assertNull(controller.drift("BTC-USDT", null, 48).getData().get("avgDriftScore"));
    }

    @Test
    void inconclusiveTrainingLeaseShouldRemainServiceUnavailable() throws Exception {
        ModelTrainingGovernanceService governance = mock(ModelTrainingGovernanceService.class);
        when(governance.startTraining(any(), any())).thenThrow(
                new ModelTrainingGovernanceService.TrainingRenewalInconclusiveException(
                        "controlled training lease renewal could not be confirmed",
                        new IllegalStateException("database unavailable")));
        AnalysisAdvancedController controller = controllerWithTrainingGovernance(governance);

        BusinessException failure = assertThrows(BusinessException.class,
                () -> controller.startControlledModelTraining(Map.of(
                        "modelName", "dl-v1",
                        "modelVersion", "dl-v1.real-1",
                        "timeframe", "1m",
                        "symbols", List.of("BTC-USDT"),
                        "lookbackDays", 30,
                        "horizonMinutes", 15,
                        "sampleLimit", 5_000)));

        assertEquals(10004, failure.getBizCode());
    }

    private AnalysisAdvancedController controllerWithTrainingGovernance(
            ModelTrainingGovernanceService governance) {
        return new AnalysisAdvancedController(
                mock(AnalysisService.class), mock(BacktestRunStore.class), mock(BacktestRunPersistenceService.class),
                mock(OnChainAnalyticsRepository.class), mock(ModelOutcomeRecommendationService.class), mock(ModelGateMonitorService.class),
                new ModelProperties(), governance);
    }

    @Test
    void attributionShouldThrowNotFoundWhenRunIsMissing() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        when(persistenceService.canAccessRun("missing-run")).thenReturn(false);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> controller.attribution("missing-run"));

        assertEquals(40002, exception.getBizCode());
        assertEquals("run not found: missing-run", exception.getMessage());
    }

    @Test
    void modelOutcomesWithoutSamplesReportUnknownInsteadOfZero() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, mock(BacktestRunStore.class), mock(BacktestRunPersistenceService.class),
                mock(OnChainAnalyticsRepository.class), mock(ModelOutcomeRecommendationService.class), modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        when(analysisService.getModelSignalOutcomes("BTC-USDT", "nope", null, 120)).thenReturn(List.of());
        when(modelGateMonitorService.getCurrentOrEvaluateGate(org.mockito.ArgumentMatchers.eq("BTC-USDT"),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "stat-v1", "dl-v1", "NO_DATA", "", "stat-v1",
                        "NO_DATA", "HOLD_BASELINE", false, 0L, null, null,
                        List.of("no-scorecard-data"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(AuditHistory.observed(List.of()));

        Map<String, Object> data = controller.modelOutcomes("BTC-USDT", "nope", null, 120).getData();

        assertEquals(0, data.get("sampleCount"));
        // FR-05：没有样本时命中率、平均收益、覆盖率都未知，不能写成 0
        assertNull(data.get("hitRate"));
        assertNull(data.get("avgReturnBps"));
        assertNull(data.get("avgAlignedReturnBps"));
        assertNull(data.get("avgMaxAdverseExcursionBps"));
        assertNull(data.get("outcomeCoverage"));
        assertNull(data.get("horizonMinutes"));
        ModelGateMonitorService.ModelGateSnapshot gate = (ModelGateMonitorService.ModelGateSnapshot) data.get("gate");
        assertNull(gate.hitRate());
        assertNull(gate.avgAlignedReturnBps());
    }

    @Test
    void modelOutcomesShouldExposeHitRateAndAlignedReturnSummary() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));

        when(analysisService.getModelSignalOutcomes("BTC-USDT", "stat-v1", 15, 120)).thenReturn(List.of(
                Map.of("outcome", "HIT", "return_bps", 24.5d, "aligned_return_bps", 24.5d,
                        "max_adverse_excursion_bps", 8.0d),
                Map.of("outcome", "MISS", "return_bps", -10.0d, "aligned_return_bps", -10.0d,
                        "max_adverse_excursion_bps", 20.0d),
                Map.of("outcome", "HIT", "return_bps", 12.0d, "aligned_return_bps", 12.0d,
                        "max_adverse_excursion_bps", 11.0d)));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "stat-v1", "dl-v1", "KEEP_BASELINE", "stat-v1", "stat-v1",
                        "BASELINE_LOCKED", "KEEP_BASELINE", true, 24L, 62.5d, 11.8d,
                        List.of("baseline-still-best"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(AuditHistory.observed(List.of()));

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
        assertEquals(13.0d, (Double) data.get("avgMaxAdverseExcursionBps"));
        assertEquals(false, data.get("activePath"));
        assertEquals("COMPARE", data.get("pathType"));
        assertEquals(3, data.get("sampleCount"));
        assertEquals(3L, data.get("observedOutcomeCount"));
        assertEquals(100.0d, (Double) data.get("outcomeCoverage"));
        assertEquals(0.0d, (Double) data.get("syntheticExposure"));
        assertEquals("OBSERVED_OUTCOME", data.get("metricScope"));
        assertEquals("CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M", data.get("provenance"));
    }

    @Test
    void modelOutcomesShouldUseActivePathWhenRequestedModelIsBlank() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));

        List<Map<String, Object>> scorecards = List.of(
                Map.of("model_name", "dl-v1", "horizon_minutes", 15, "hit_rate", 70.0d));
        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(24), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(scorecards);
        when(modelOutcomeRecommendationService.recommend("BTC-USDT", 24, scorecards)).thenReturn(Map.of(
                "status", "PROMOTE_CANARY",
                "recommendedModel", "dl-v1"));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                        "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 32L, 70.0d, 15.2d,
                        List.of("canary-outperforms-baseline"), Map.of(), 1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(AuditHistory.observed(List.of()));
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({",1m", "1m,1m", "' 5m ',5m", "15m,15m", "1h,1h"})
    void modelSignalsReadCanonicalTimeframesIndependentlyOfPublicationSelection(
            String requestedTimeframe, String effectiveTimeframe) {
        ModelProperties properties = new ModelProperties();
        properties.setFeatureTimeframes(List.of("1m"));
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                properties, mock(ModelTrainingGovernanceService.class));

        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(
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
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(AuditHistory.observed(List.of()));
        when(analysisService.getActiveModelSignals("BTC-USDT", effectiveTimeframe, 120)).thenReturn(List.of(
                Map.of("model_name", "stat-v1", "signal", "BUY", "gate_status", "BASELINE_LOCKED")));

        ApiResponse<Map<String, Object>> response = controller.modelSignals("BTC-USDT", "", requestedTimeframe, 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("stat-v1", data.get("model"));
        assertEquals(effectiveTimeframe, data.get("timeframe"));
        assertEquals("stat-v1", data.get("effectiveModel"));
        assertEquals(true, data.get("activeWritePath"));
        assertInstanceOf(Map.class, data.get("recommendation"));
        assertInstanceOf(ModelGateMonitorService.ModelGateSnapshot.class, data.get("gate"));
        assertInstanceOf(List.class, data.get("items"));
        verify(analysisService).getActiveModelSignals("BTC-USDT", effectiveTimeframe, 120);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"4h", "1d", "1M", "bogus"})
    void modelSignalsRefuseATimeframeTheyDoNotServeInsteadOfAnsweringWith1m(String timeframe) {
        // FR-24：此前不支持的 timeframe 被静默改成 1m，前端在 4 小时、日线图上标的是 1 分钟信号
        AnalysisService analysisService = mock(AnalysisService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, mock(BacktestRunStore.class), mock(BacktestRunPersistenceService.class),
                mock(OnChainAnalyticsRepository.class), mock(ModelOutcomeRecommendationService.class), modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));

        BusinessException refused = assertThrows(BusinessException.class,
                () -> controller.modelSignals("BTC-USDT", null, timeframe, 120));

        assertEquals(400, refused.getHttpStatus().value());
        assertEquals(true, refused.getMessage().contains(timeframe) && refused.getMessage().contains("1h"),
                refused.getMessage());
        verify(analysisService, never()).getActiveModelSignals(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        verify(modelGateMonitorService, never()).getCurrentOrEvaluateGate(any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void modelDriftSaysTheThresholdsItsStatesAreJudgedBy() {
        // FR-04：漂移状态按配置的阈值判定，阈值此前不随响应返回
        AnalysisService analysisService = mock(AnalysisService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        ModelProperties properties = new ModelProperties();
        properties.getDrift().setWarnThreshold(1.2);
        properties.getDrift().setAlertThreshold(2.0);
        properties.getDrift().setWindowMinutes(90);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, mock(BacktestRunStore.class), mock(BacktestRunPersistenceService.class),
                null, mock(ModelOutcomeRecommendationService.class), modelGateMonitorService,
                properties, mock(ModelTrainingGovernanceService.class));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 72)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "KEEP_BASELINE", "stat-v1", "stat-v1",
                        "BASELINE_LOCKED", "KEEP_BASELINE", true, 24L, 62.5d, 11.8d,
                        List.of(), Map.of(), 1_713_600_000_000L));

        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5))
                .thenReturn(AuditHistory.observed(List.of()));

        Map<String, Object> data = controller.modelDrift("BTC-USDT", null, 48).getData();

        assertEquals(Map.of("warn", 1.2, "alert", 2.0, "windowMinutes", 90), data.get("thresholds"));
    }

    @Test
    void modelOutcomeScorecardShouldExposeBestCandidateAndItems() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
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

        when(analysisService.getModelOutcomeScorecards(org.mockito.ArgumentMatchers.eq("BTC-USDT"), org.mockito.ArgumentMatchers.eq(""),
                org.mockito.ArgumentMatchers.eq(72), org.mockito.ArgumentMatchers.eq(12), org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(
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
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 5)).thenReturn(AuditHistory.observed(List.of(
                Map.of("changeType", "STATUS_CHANGED", "selectedModel", "stat-v1"))));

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
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));

        assertEquals(72, controller.resolveGateLookbackHours(null));
        assertEquals(24, controller.resolveGateLookbackHours(15));
        assertEquals(24, controller.resolveGateLookbackHours(60));
        assertEquals(24, controller.resolveGateLookbackHours(240));
        assertEquals(48, controller.resolveGateLookbackHours(1440));
        assertEquals(720, controller.resolveGateLookbackHours(30 * 24 * 60));
    }

    @Test
    void modelGateShouldExposeSelectedModelAndHistory() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 72)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                        "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 36L, 68.0d, 15.2d,
                        List.of("canary-outperforms-baseline"), Map.of("model_name", "dl-v1"),
                        1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 10)).thenReturn(AuditHistory.observed(List.of(
                Map.of("changeType", "MODEL_SWITCHED", "selectedModel", "dl-v1"))));

        ApiResponse<Map<String, Object>> response = controller.modelGate("BTC-USDT", 72);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertInstanceOf(ModelGateMonitorService.ModelGateSnapshot.class, data.get("gate"));
        assertInstanceOf(List.class, data.get("history"));
    }

    @Test
    void modelGovernanceShouldExposeChampionChallengerAndDecision() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        ModelGateMonitorService.ModelGateSnapshot gate = new ModelGateMonitorService.ModelGateSnapshot(
                "BTC-USDT", 72, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 36L, 68.0d, 15.2d,
                List.of("canary-outperforms-baseline"), Map.of("model_name", "dl-v1"),
                1_713_600_000_000L);
        ModelGateMonitorService.ModelGovernanceSnapshot governance =
                new ModelGateMonitorService.ModelGovernanceSnapshot(
                        "BTC-USDT",
                        72,
                        true,
                        1_713_600_000_000L,
                        new ModelVersionRegistry.RegistryReadiness(
                                true,
                                "PASS",
                                "technical-1m-v1",
                                List.of("1m", "5m", "15m", "1h"),
                                List.of(
                                        new ModelVersionRegistry.ModelRegistryEntry(
                                                "baseline", "stat-v1", "stat-v1.technical-v1",
                                                "rule-calibrated-bootstrap"),
                                        new ModelVersionRegistry.ModelRegistryEntry(
                                                "canary", "dl-v1", "linear-bootstrap-2026-08",
                                                "bootstrap-no-historical-data")),
                                List.of()),
                        new ModelGateMonitorService.ModelGovernanceCandidate(
                                "champion", "stat-v1", "stat-v1.technical-v1",
                                "rule-calibrated-bootstrap", 0.9d, false),
                        new ModelGateMonitorService.ModelGovernanceCandidate(
                                "challenger", "dl-v1", "linear-bootstrap-2026-08",
                                "bootstrap-no-historical-data", 0.1d, true),
                        0.1d,
                        gate,
                        new ModelGateMonitorService.ModelGovernanceDecision(
                                "PROMOTE_CHALLENGER",
                                "SWITCH_CHAMPION_TO_CHALLENGER",
                                "dl-v1",
                                "stat-v1",
                                "dl-v1",
                                "dl-v1",
                                true,
                                true,
                                false,
                                false,
                                true,
                                List.of("canary-outperforms-baseline")));
        when(modelGateMonitorService.getCurrentOrEvaluateGovernance("BTC-USDT", 72)).thenReturn(governance);
        when(modelGateMonitorService.getPhysicalRegistrySnapshot(20)).thenReturn(
                new ModelVersionRegistry.PhysicalRegistrySnapshot(
                        true,
                        true,
                        "PASS",
                        List.of(new ModelVersionRegistry.PhysicalModelRegistryEntry(
                                "baseline", "stat-v1", "stat-v1.technical-v1", "technical-1m-v1",
                                "rule-calibrated-bootstrap", "registry://models/stat-v1/technical-v1",
                                "sha256-stat-v1", "clickhouse://ads_feature_snapshot_1m/bootstrap-rule-calibration",
                                "{}", "ACTIVE", "mlops", null, null, null)),
                        List.of(),
                        AuditHistory.Status.EMPTY,
                        List.of(),
                        1_713_600_000_000L));
        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 10)).thenReturn(AuditHistory.observed(List.of(
                Map.of("changeType", "MODEL_SWITCHED", "selectedModel", "dl-v1"))));

        ApiResponse<Map<String, Object>> response = controller.modelGovernance("BTC-USDT", 72);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertInstanceOf(ModelGateMonitorService.ModelGovernanceSnapshot.class, data.get("governance"));
        assertInstanceOf(ModelVersionRegistry.PhysicalRegistrySnapshot.class, data.get("physicalRegistry"));
        assertInstanceOf(List.class, data.get("history"));
        ModelGateMonitorService.ModelGovernanceSnapshot actual =
                (ModelGateMonitorService.ModelGovernanceSnapshot) data.get("governance");
        ModelVersionRegistry.PhysicalRegistrySnapshot registry =
                (ModelVersionRegistry.PhysicalRegistrySnapshot) data.get("physicalRegistry");
        assertEquals("PROMOTE_CHALLENGER", actual.decision().status());
        assertEquals("dl-v1", actual.decision().effectiveChampionModel());
        assertEquals("challenger", actual.challenger().role());
        assertEquals("PASS", registry.status());
        assertEquals(AuditHistory.Status.EMPTY, registry.auditStatus());
        assertEquals(AuditHistory.Status.AVAILABLE, data.get("historyStatus"));

        when(modelGateMonitorService.getRecentGateAudits("BTC-USDT", 10))
                .thenReturn(AuditHistory.unavailable());
        ApiResponse<Map<String, Object>> degraded = controller.modelGovernance("BTC-USDT", 72);
        assertEquals(200, degraded.getCode());
        assertNotNull(degraded.getData());
        assertEquals(AuditHistory.Status.UNAVAILABLE, degraded.getData().get("historyStatus"));
        assertEquals(List.of(), degraded.getData().get("history"));
        assertEquals(governance, degraded.getData().get("governance"));
        assertEquals(registry, degraded.getData().get("physicalRegistry"));
    }

    @Test
    void registerModelArtifactShouldAcceptTrainingManifestShape() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        ModelVersionRegistry.PhysicalModelRegistryEntry entry =
                new ModelVersionRegistry.PhysicalModelRegistryEntry(
                        "canary", "dl-v1", "dl-v1.real-20260430", "technical-1m-v1",
                        "2026-04-01..2026-04-30", "models/signal_model.json", "sha256-real",
                        "clickhouse://dataset", "{\"accuracy\":0.61}", "TRAINED", "mlops",
                        null, null, null);
        when(modelGateMonitorService.registerModelArtifact(any())).thenReturn(entry);

        ApiResponse<ModelVersionRegistry.PhysicalModelRegistryEntry> response = controller.registerModelArtifact(Map.of(
                "role", "canary",
                "modelName", "dl-v1",
                "modelVersion", "dl-v1.real-20260430",
                "featureVersion", "technical-1m-v1",
                "trainingWindow", "2026-04-01..2026-04-30",
                "trainingDataset", "clickhouse://dataset",
                "status", "TRAINED",
                "registeredBy", "mlops",
                "artifacts", Map.of(
                        "model", "models/signal_model.json",
                        "modelSha256", "sha256-real"),
                "metrics", Map.of("accuracy", 0.61)));

        var registrationCaptor = forClass(ModelVersionRegistry.ModelRegistryRegistration.class);
        verify(modelGateMonitorService).registerModelArtifact(registrationCaptor.capture());
        assertEquals(200, response.getCode());
        assertEquals("dl-v1.real-20260430", response.getData().modelVersion());
        assertEquals("models/signal_model.json", registrationCaptor.getValue().artifactUri());
        assertEquals("sha256-real", registrationCaptor.getValue().artifactSha256());
    }

    @Test
    void promoteModelArtifactShouldAcceptGovernanceTransitionPayload() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        ModelVersionRegistry.PhysicalModelRegistryEntry target =
                new ModelVersionRegistry.PhysicalModelRegistryEntry(
                        "canary", "dl-v1", "dl-v1.real-20260430", "technical-1m-v1",
                        "2026-04-01..2026-04-30", "models/signal_model.json", "sha256-real",
                        "clickhouse://dataset", "{\"accuracy\":0.61}", "ACTIVE", "mlops-lead",
                        null, null, null);
        when(modelGateMonitorService.promoteModelArtifact(any())).thenReturn(
                new ModelVersionRegistry.ModelRegistryTransitionResult(
                        "PROMOTE",
                        target,
                        List.of(),
                        "outcome gate passed",
                        "mlops-lead",
                        null));

        ApiResponse<ModelVersionRegistry.ModelRegistryTransitionResult> response = controller.promoteModelArtifact(Map.of(
                "role", "canary",
                "model", "dl-v1",
                "version", "dl-v1.real-20260430",
                "promotedBy", "mlops-lead",
                "reason", "outcome gate passed"));

        var requestCaptor = forClass(ModelVersionRegistry.ModelRegistryTransitionRequest.class);
        verify(modelGateMonitorService).promoteModelArtifact(requestCaptor.capture());
        assertEquals(200, response.getCode());
        assertEquals("PROMOTE", response.getData().action());
        assertEquals("ACTIVE", response.getData().target().status());
        assertEquals("dl-v1", requestCaptor.getValue().modelName());
        assertEquals("dl-v1.real-20260430", requestCaptor.getValue().modelVersion());
        assertEquals("system", requestCaptor.getValue().operator());
    }

    @Test
    void onChainExchangeFlowShouldExposeSummaryAndRecentItems() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        OnChainAnalyticsRepository onChainAnalyticsRepository = mock(OnChainAnalyticsRepository.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                onChainAnalyticsRepository, modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        when(onChainAnalyticsRepository.queryExchangeFlowSummary("BTC-USDT", 72)).thenReturn(Map.of(
                "std_symbol", "BTC-USDT",
                "netflow_usd", 1_250_000.0d,
                "latest_signal", "EXCHANGE_INFLOW",
                "confidence", 0.86d,
                "window_count", 24,
                "whale_count", 3,
                "transfer_count", 12));
        when(onChainAnalyticsRepository.queryRecentExchangeFlows("BTC-USDT", 72, 24)).thenReturn(List.of(
                Map.of("window_start", "2026-04-30 12:00:00", "netflow_signal", "EXCHANGE_INFLOW")));
        when(onChainAnalyticsRepository.queryLabelCoverage("BTC-USDT", 72)).thenReturn(Map.of(
                "std_symbol", "BTC-USDT",
                "transfer_count", 12,
                "labeled_address_refs", 20,
                "label_coverage", 0.83d,
                "labeled_transfer_ratio", 0.91d,
                "status", "READY"));

        ApiResponse<Map<String, Object>> response = controller.onChainExchangeFlow("BTC-USDT", 72, 24);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertEquals("BTC-USDT", data.get("symbol"));
        assertEquals("ads_onchain_exchange_flow_1h", data.get("evidenceSource"));
        assertInstanceOf(Map.class, data.get("summary"));
        assertInstanceOf(List.class, data.get("items"));
        assertInstanceOf(Map.class, data.get("labelCoverage"));
        Map<?, ?> evidenceScore = (Map<?, ?>) data.get("evidenceScore");
        assertEquals("STRONG", evidenceScore.get("grade"));
        verify(onChainAnalyticsRepository).queryExchangeFlowSummary("BTC-USDT", 72);
        verify(onChainAnalyticsRepository).queryRecentExchangeFlows("BTC-USDT", 72, 24);
        verify(onChainAnalyticsRepository).queryLabelCoverage("BTC-USDT", 72);
    }

    @Test
    void timeframeConfluenceShouldExposeMultiFrameDecision() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        when(analysisService.getMultiTimeframeConfluence("BTC-USDT")).thenReturn(Map.of(
                "symbol", "BTC-USDT",
                "status", "STRONG_CONFLUENCE",
                "signal", "BUY",
                "dominantDirection", "BULLISH",
                "confidence", 78.5d,
                "timeframes", List.of(Map.of("timeframe", "1m", "direction", "BULLISH"))));

        ApiResponse<Map<String, Object>> response = controller.timeframeConfluence("BTC-USDT");

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("STRONG_CONFLUENCE", data.get("status"));
        assertEquals("BUY", data.get("signal"));
        assertInstanceOf(List.class, data.get("timeframes"));
    }

    @Test
    void riskDecisionShouldExposeRealtimeExecutionIntent() {
        AnalysisService analysisService = mock(AnalysisService.class);
        BacktestRunStore backtestRunStore = mock(BacktestRunStore.class);
        BacktestRunPersistenceService persistenceService = mock(BacktestRunPersistenceService.class);
        ModelOutcomeRecommendationService modelOutcomeRecommendationService = mock(ModelOutcomeRecommendationService.class);
        ModelGateMonitorService modelGateMonitorService = mock(ModelGateMonitorService.class);
        AnalysisAdvancedController controller = new AnalysisAdvancedController(
                analysisService, backtestRunStore, persistenceService,
                mock(OnChainAnalyticsRepository.class), modelOutcomeRecommendationService, modelGateMonitorService,
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        when(analysisService.getRealtimeRiskDecision("BTC-USDT", new BigDecimal("10000"), 1.0d)).thenReturn(Map.of(
                "symbol", "BTC-USDT",
                "decisionStatus", "READY",
                "riskLevel", "MEDIUM",
                "action", "OPEN_LONG",
                "orderIntent", Map.of(
                        "entryPrice", new BigDecimal("100.00000000"),
                        "stopLossPrice", new BigDecimal("99.20000000"),
                        "takeProfitPrice", new BigDecimal("101.60000000"))));

        ApiResponse<Map<String, Object>> response = controller.riskDecision("BTC-USDT", new BigDecimal("10000"), 1.0d);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("READY", data.get("decisionStatus"));
        assertEquals("OPEN_LONG", data.get("action"));
        assertInstanceOf(Map.class, data.get("orderIntent"));
    }
}
