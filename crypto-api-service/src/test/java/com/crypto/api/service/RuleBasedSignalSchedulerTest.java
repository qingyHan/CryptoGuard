package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelDecisionRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static com.crypto.api.testsupport.MockitoGenericSupport.listCaptor;
import static java.util.Map.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RuleBasedSignalSchedulerTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 4, 30, 10, 2);
    private static final Clock CLOCK = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);

    @Mock
    private FeatureModelRepository featureModelRepository;

    @Mock
    private ModelGateMonitorService modelGateMonitorService;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void driftMonitorWritesOneBaselineRecordForACompleteWindow() {
        ModelProperties properties = buildProperties();
        LocalDateTime bucketTs = floorToInterval(DateTimeUtil.nowUtc(), properties.getDriftIntervalMs());
        when(featureModelRepository.queryFeatureSnapshots(eq(List.of("BTC-USDT")), any(), any()))
                .thenReturn(buildDriftSnapshots(bucketTs));
        when(featureModelRepository.existsModelDrift("BTC-USDT", properties.getBaselineModelName(), bucketTs))
                .thenReturn(false);

        newScheduler(properties).runDriftMonitor();

        ArgumentCaptor<List<ModelDriftRecord>> captor = listCaptor();
        verify(featureModelRepository).insertModelDrifts(captor.capture());
        Assertions.assertEquals(1, captor.getValue().size());
        Assertions.assertEquals(bucketTs, captor.getValue().getFirst().ts());
        Assertions.assertEquals(properties.getBaselineModelName(), captor.getValue().getFirst().modelName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Z", "+08:00"})
    void inferenceWritesDeterministicBaselineAndActiveSignalFromJdbcTimes(String offset) throws Exception {
        ModelProperties properties = buildProperties();
        LocalDateTime latestTs = NOW.minusMinutes(2);
        LocalDateTime closedAt = latestTs.plusMinutes(1);
        LocalDateTime availableAt = closedAt.plusNanos(349_000_000);
        ZoneOffset jdbcOffset = ZoneOffset.of(offset);
        Map<String, Object> snapshot = new LinkedHashMap<>(completeSnapshot(latestTs, "UP"));
        snapshot.put("source_window_end", closedAt);
        snapshot.put("closed_at", closedAt.atOffset(ZoneOffset.UTC).withOffsetSameInstant(jdbcOffset));
        snapshot.put("available_at", availableAt.atOffset(ZoneOffset.UTC).withOffsetSameInstant(jdbcOffset));
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(snapshot));
        baselineGate();

        newScheduler(properties).runInference();

        ArgumentCaptor<ModelDecisionRecord> decisions = ArgumentCaptor.forClass(ModelDecisionRecord.class);
        verify(featureModelRepository).insertModelDecision(decisions.capture());
        ModelDecisionRecord decision = decisions.getValue();
        Assertions.assertEquals(1, decision.signals().size());
        Assertions.assertEquals("rule-baseline", decision.selectedModel());
        Assertions.assertEquals("technical-1m", decision.signals().getFirst().featureVersion());
        Assertions.assertEquals("BASELINE_LOCKED", decision.gateStatus());
        Assertions.assertEquals(latestTs, decision.signals().getFirst().featureTs());
        Assertions.assertEquals(decision.decidedAt().withNano(0), decision.signals().getFirst().ts());
        Assertions.assertTrue(decision.evaluationTs().isAfter(decision.decidedAt()));
        Assertions.assertEquals(availableAt.toInstant(ZoneOffset.UTC).toString(),
                new ObjectMapper().readTree(decision.inputJson()).path("availableAt").asText());
    }

    @Test
    void inferenceSkipsSnapshotsWithoutTheFrozenFeatureContract() {
        ModelProperties properties = buildProperties();
        LocalDateTime latestTs = NOW.minusMinutes(2);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(Map.ofEntries(
                        entry("std_symbol", "BTC-USDT"), entry("timeframe", "1m"),
                        entry("latest_ts", latestTs), entry("rsi", 50.0d),
                        entry("feature_spec_digest", "wrong"))));

        newScheduler(properties).runInference();

        verify(featureModelRepository, never()).insertModelDecision(any());
    }

    @Test
    void publicationRecoveryDrainsStartupBacklogBeforeReadingFeaturesAndSkipsHealthyTicks() {
        var symbols = List.of("BTC-USDT");
        when(featureModelRepository.acknowledgePendingModelDecisions()).thenReturn(true, false);
        when(featureModelRepository.queryLatestFeatureSnapshots(symbols)).thenReturn(List.of());
        var scheduler = newScheduler(buildProperties());

        scheduler.runInference();
        scheduler.runInference();
        scheduler.runInference();
        scheduler.requestDecisionPublicationRecheck();
        scheduler.runInference();

        var ordered = inOrder(featureModelRepository);
        ordered.verify(featureModelRepository).acknowledgePendingModelDecisions();
        ordered.verify(featureModelRepository).queryLatestFeatureSnapshots(symbols);
        ordered.verify(featureModelRepository).acknowledgePendingModelDecisions();
        ordered.verify(featureModelRepository, times(2)).queryLatestFeatureSnapshots(symbols);
        ordered.verify(featureModelRepository).acknowledgePendingModelDecisions();
        ordered.verify(featureModelRepository).queryLatestFeatureSnapshots(symbols);
        ordered.verifyNoMoreInteractions();
    }

    @Test
    void uncertainDecisionWriteRearmsPublicationRecoveryEvenWithoutAnotherFeature() {
        var symbols = List.of("BTC-USDT");
        var decisionWriteFailure = new org.springframework.dao.DataAccessResourceFailureException("ambiguous write");
        when(featureModelRepository.queryLatestFeatureSnapshots(symbols))
                .thenReturn(List.of(completeSnapshot(NOW.minusMinutes(2), "UP")), List.of());
        doThrow(decisionWriteFailure).when(featureModelRepository).insertModelDecision(any());
        baselineGate();
        var scheduler = newScheduler(buildProperties());

        Assertions.assertSame(decisionWriteFailure, Assertions.assertThrows(
                org.springframework.dao.DataAccessResourceFailureException.class, scheduler::runInference));
        scheduler.runInference();

        var ordered = inOrder(featureModelRepository);
        ordered.verify(featureModelRepository).acknowledgePendingModelDecisions();
        ordered.verify(featureModelRepository).queryLatestFeatureSnapshots(symbols);
        ordered.verify(featureModelRepository).insertModelDecision(any());
        ordered.verify(featureModelRepository).acknowledgePendingModelDecisions();
        ordered.verify(featureModelRepository).queryLatestFeatureSnapshots(symbols);
        verify(featureModelRepository, times(2)).acknowledgePendingModelDecisions();
    }

    @ParameterizedTest
    @MethodSource("unusableLiveInputs")
    void unusableLiveInputCannotReachGatePredictionOrDecisionHistory(String field, Object value) {
        ModelProperties properties = buildProperties();
        Map<String, Object> snapshot = new LinkedHashMap<>(completeSnapshot(NOW.minusMinutes(2), "UP"));
        snapshot.put(field, value);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(snapshot));
        ModelPredictionClient client = org.mockito.Mockito.mock(ModelPredictionClient.class);

        newScheduler(properties, client).runInference();

        org.mockito.Mockito.verifyNoInteractions(modelGateMonitorService, client);
        verify(featureModelRepository, never()).queryLatestDecisionContext(any(), any());
        verify(featureModelRepository, never()).insertModelDecision(any());
    }

    static Stream<Arguments> unusableLiveInputs() {
        return Stream.of(Arguments.of("latest_ts", NOW.minusMinutes(3).minusNanos(1)),
                Arguments.of("latest_ts", NOW.plusMinutes(1)), Arguments.of("latest_ts", null),
                Arguments.of("available_at", NOW.plusSeconds(1)), Arguments.of("available_at", NOW.minusMinutes(3)),
                Arguments.of("timeframe", null), Arguments.of("timeframe", ""),
                Arguments.of("feature_version", null), Arguments.of("feature_version", ""),
                Arguments.of("rsi", null), Arguments.of("macd", null), Arguments.of("vol", null),
                Arguments.of("vol", -1), Arguments.of("macd", Double.POSITIVE_INFINITY),
                Arguments.of("source_window_start", NOW.plusMinutes(1)));
    }

    @Test
    void inputThatExpiresDuringInferenceDoesNotPublishANewDecision() {
        ModelProperties properties = buildProperties();
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(completeSnapshot(NOW.minusMinutes(2), "UP")));
        baselineGate();
        Clock clock = org.mockito.Mockito.mock(Clock.class);
        when(clock.instant()).thenReturn(CLOCK.instant(), NOW.plusMinutes(2).toInstant(ZoneOffset.UTC));
        RuleBasedSignalScheduler scheduler = new RuleBasedSignalScheduler(featureModelRepository, properties,
                immediateCoordinator, modelGateMonitorService, new ModelPredictionClient(null),
                new ModelVersionRegistry(properties), new LiveFeaturePolicy(properties, clock));

        scheduler.runInference();

        verify(featureModelRepository, never()).insertModelDecision(any());
    }

    @Test
    void selectedCanaryUsesApprovedArtifactThroughPythonClient() throws Exception {
        ModelProperties properties = buildProperties();
        properties.setCanaryArtifactSha256("a".repeat(64));
        LocalDateTime latestTs = NOW.minusMinutes(2);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(completeSnapshot(latestTs, "UP")));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24))
                .thenReturn(new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "rule-baseline", "linear-candidate", "PROMOTE_CANARY",
                        "linear-candidate", "linear-candidate", "CANARY_PROMOTED", "SWITCH_TO_CANARY",
                        true, 1L, 0.7d, 0.0d, List.<String>of(), Map.<String, Object>of(),
                        Instant.now().toEpochMilli()));
        ModelPredictionClient client = org.mockito.Mockito.mock(ModelPredictionClient.class);
        when(client.snapshotPayload(any())).thenCallRealMethod();
        when(client.predict(any(), eq("a".repeat(64)), any()))
                .thenReturn(Optional.of(new ModelPredictionClient.Prediction(
                        new BigDecimal("0.700000"), "a".repeat(64))));

        newScheduler(properties, client).runInference();

        ArgumentCaptor<ModelDecisionRecord> decisions = ArgumentCaptor.forClass(ModelDecisionRecord.class);
        verify(featureModelRepository).insertModelDecision(decisions.capture());
        ModelDecisionRecord decision = decisions.getValue();
        Assertions.assertEquals(2, decision.signals().size());
        Assertions.assertTrue(decision.signals().stream()
                .anyMatch(record -> "linear-candidate".equals(record.modelName())
                        && "BUY".equals(record.signal())
                        && new BigDecimal("0.700000").equals(record.score())));
        Assertions.assertEquals("linear-candidate", decision.selectedModel());
        Assertions.assertEquals(58.4d, new ObjectMapper()
                .readTree(decision.inputJson()).path("rsi14").asDouble());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void revisedInputCreatesANewDecisionAndUnchangedRedeliveryDoesNot(boolean valuesChanged) throws Exception {
        ModelProperties properties = buildProperties();
        LocalDateTime featureTs = NOW.minusMinutes(2);
        Map<String, Object> original = completeSnapshot(featureTs, "UP");
        Map<String, Object> revised = new LinkedHashMap<>(original);
        if (valuesChanged) {
            revised.put("trend", "DOWN");
            revised.put("rsi", 20.0d);
            revised.put("feature_set_hash", "b".repeat(64));
        }
        revised.put("fact_id", "2".repeat(64));
        Map<String, Object> redelivered = new LinkedHashMap<>(revised);
        redelivered.put("available_at", featureTs.plusMinutes(1).plusSeconds(5));
        Map<String, Object> revisited = new LinkedHashMap<>(original);
        revisited.put("fact_id", "3".repeat(64));
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenAnswer(new org.mockito.stubbing.Answer<List<Map<String, Object>>>() {
                    private final java.util.Iterator<Map<String, Object>> snapshots = List.of(original, revised, redelivered, revisited).iterator();
                    @Override
                    public List<Map<String, Object>> answer(org.mockito.invocation.InvocationOnMock call) {
                        return List.of(snapshots.next());
                    }
                });
        baselineGate();
        List<ModelDecisionRecord> written = new ArrayList<>();
        when(featureModelRepository.queryLatestDecisionContext("BTC-USDT", "1m"))
                .thenAnswer(call -> written.isEmpty() ? "" : written.getLast().contextHash());
        org.mockito.Mockito.doAnswer(call -> { written.add(call.getArgument(0)); return null; })
                .when(featureModelRepository).insertModelDecision(any());
        RuleBasedSignalScheduler scheduler = newScheduler(properties);
        LocalDateTime before = NOW;
        scheduler.runInference();
        scheduler.runInference();
        scheduler.runInference();
        scheduler.runInference();

        Assertions.assertEquals(3, written.size());
        Assertions.assertNotEquals(written.get(0).decisionId(), written.get(1).decisionId());
        Assertions.assertNotEquals(written.get(0).decisionId(), written.get(2).decisionId());
        Assertions.assertNotEquals(written.get(0).contextHash(), written.get(2).contextHash());
        Assertions.assertEquals(written.get(0).signals().getFirst().score(), written.get(2).signals().getFirst().score());
        if (valuesChanged) {
            Assertions.assertNotEquals(written.get(0).signals().getFirst().score(), written.get(1).signals().getFirst().score());
        } else {
            Assertions.assertEquals(written.get(0).signals().getFirst().score(), written.get(1).signals().getFirst().score());
        }
        var json = new ObjectMapper();
        Assertions.assertEquals(58.4d, json.readTree(written.get(0).inputJson()).path("rsi14").asDouble());
        Assertions.assertEquals(valuesChanged ? 20.0d : 58.4d, json.readTree(written.get(1).inputJson()).path("rsi14").asDouble());
        for (int index = 0; index < written.size(); index++) {
            Assertions.assertEquals(Integer.toString(index + 1).repeat(64),
                    json.readTree(written.get(index).inputJson()).path("snapshotId").asText());
        }
        for (ModelDecisionRecord decision : written) {
            Assertions.assertEquals(properties.getSignal().getBuyThreshold(), json.readTree(decision.contextJson()).path("buyThreshold").asDouble());
            Assertions.assertEquals(featureTs, decision.signals().getFirst().featureTs());
            Assertions.assertFalse(decision.decidedAt().isBefore(before));
            Assertions.assertTrue(decision.evaluationTs().isAfter(decision.decidedAt()));
        }
    }

    @Test
    void decisionHistoryReadFailureDoesNotEmitAReplacement() {
        ModelProperties properties = buildProperties();
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(completeSnapshot(NOW.minusMinutes(2), "UP")));
        baselineGate();
        when(featureModelRepository.queryLatestDecisionContext("BTC-USDT", "1m"))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
        Assertions.assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, () -> newScheduler(properties).runInference());
        verify(featureModelRepository, never()).insertModelDecision(any());
    }

    private void baselineGate() {
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24))
                .thenReturn(new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "rule-baseline", "linear-candidate", "KEEP_BASELINE",
                        "rule-baseline", "rule-baseline", "BASELINE_LOCKED", "KEEP_BASELINE", true,
                        20L, 55.0d, 2.0d, List.of("candidate_unavailable"), Map.of(), Instant.now().toEpochMilli()));
    }

    private RuleBasedSignalScheduler newScheduler(ModelProperties properties) {
        return newScheduler(properties, new ModelPredictionClient(null));
    }

    private RuleBasedSignalScheduler newScheduler(ModelProperties properties, ModelPredictionClient client) {
        return new RuleBasedSignalScheduler(featureModelRepository, properties, immediateCoordinator,
                modelGateMonitorService, client, new ModelVersionRegistry(properties), new LiveFeaturePolicy(properties, CLOCK));
    }

    private ModelProperties buildProperties() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setCanaryRatio(0.0);
        properties.setDriftIntervalMs(3_600_000L);
        properties.setInferenceIntervalMs(60_000L);
        properties.getDrift().setWindowMinutes(10);
        properties.setBaselineModelName("rule-baseline");
        properties.setCanaryModelName("linear-candidate");
        properties.setBaselineModelVersion("rule-baseline-2026-08");
        properties.setCanaryModelVersion("linear-candidate-2026-08");
        return properties;
    }

    private Map<String, Object> completeSnapshot(LocalDateTime ts, String trend) {
        LocalDateTime windowStart = ts.minusMinutes(119);
        return Map.ofEntries(
                entry("std_symbol", "BTC-USDT"), entry("timeframe", "1m"), entry("latest_ts", ts),
                entry("rsi", 58.4d), entry("macd", 0.82d), entry("vol", 1200.0d),
                entry("macd_ratio", 0.0082d), entry("realized_volatility_20", 0.01d),
                entry("feature_spec_digest", SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST),
                entry("trend", trend), entry("feature_version", "technical-1m"),
                entry("source_window_start", windowStart), entry("source_window_end", ts.plusSeconds(59)),
                entry("closed_at", ts.plusSeconds(59)), entry("available_at", ts.plusMinutes(1)),
                entry("lookback_bars", 120), entry("feature_set_hash", "a".repeat(64)), entry("fact_id", "1".repeat(64)));
    }

    private List<Map<String, Object>> buildDriftSnapshots(LocalDateTime bucketTs) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 20; i >= 1; i--) {
            LocalDateTime ts = bucketTs.minusMinutes(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("std_symbol", "BTC-USDT");
            row.put("ts", ts);
            row.put("rsi", 45.0 + i);
            row.put("macd", 0.1 * i);
            row.put("vol", 1000.0 + i * 10);
            rows.add(row);
        }
        return rows;
    }

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long safeIntervalMs = Math.max(60_000L, intervalMs);
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / safeIntervalMs) * safeIntervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE).withNano(0);
    }
}
