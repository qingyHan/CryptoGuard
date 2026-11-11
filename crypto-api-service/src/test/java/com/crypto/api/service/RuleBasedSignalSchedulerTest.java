package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ActiveModelSignalRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.crypto.api.testsupport.MockitoGenericSupport.listCaptor;
import static java.util.Map.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RuleBasedSignalSchedulerTest {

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

    @Test
    void inferenceWritesDeterministicBaselineAndActiveSignal() {
        ModelProperties properties = buildProperties();
        LocalDateTime latestTs = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(completeSnapshot(latestTs, "UP")));
        when(featureModelRepository.existsModelSignal("BTC-USDT", "1m", "rule-baseline", latestTs,
                "rule-baseline-2026-08", "technical-1m"))
                .thenReturn(false);
        when(featureModelRepository.queryLatestActiveModelSignal("BTC-USDT", "1m", latestTs))
                .thenReturn(Map.of());
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24))
                .thenReturn(new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "rule-baseline", "linear-candidate", "KEEP_BASELINE",
                        "rule-baseline", "rule-baseline", "BASELINE_LOCKED", "KEEP_BASELINE", true,
                        20L, 55.0d, 2.0d, List.of("candidate_unavailable"), Map.of(),
                        Instant.now().toEpochMilli()));

        newScheduler(properties).runInference();

        ArgumentCaptor<List<ModelSignalRecord>> signals = listCaptor();
        verify(featureModelRepository).insertModelSignals(signals.capture());
        Assertions.assertEquals(1, signals.getValue().size());
        Assertions.assertEquals("rule-baseline", signals.getValue().getFirst().modelName());
        Assertions.assertEquals("technical-1m", signals.getValue().getFirst().featureVersion());

        ArgumentCaptor<List<ActiveModelSignalRecord>> active = listCaptor();
        verify(featureModelRepository).insertActiveModelSignals(active.capture());
        Assertions.assertEquals("rule-baseline", active.getValue().getFirst().modelName());
        Assertions.assertEquals("BASELINE_LOCKED", active.getValue().getFirst().gateStatus());
    }

    @Test
    void inferenceSkipsSnapshotsWithoutTheFrozenFeatureContract() {
        ModelProperties properties = buildProperties();
        LocalDateTime latestTs = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(Map.ofEntries(
                        entry("std_symbol", "BTC-USDT"), entry("timeframe", "1m"),
                        entry("latest_ts", latestTs), entry("rsi", 50.0d),
                        entry("feature_spec_digest", "wrong"))));

        newScheduler(properties).runInference();

        verify(featureModelRepository, never()).insertModelSignals(any());
        verify(featureModelRepository, never()).insertActiveModelSignals(any());
    }

    @Test
    void selectedCanaryUsesApprovedArtifactThroughPythonClient() {
        ModelProperties properties = buildProperties();
        properties.setCanaryArtifactSha256("a".repeat(64));
        LocalDateTime latestTs = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT")))
                .thenReturn(List.of(completeSnapshot(latestTs, "UP")));
        when(featureModelRepository.existsModelSignal(any(), any(), any(), any(), any(), any())).thenReturn(false);
        when(featureModelRepository.queryLatestActiveModelSignal(any(), any(), any())).thenReturn(Map.of());
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24))
                .thenReturn(new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 24, "rule-baseline", "linear-candidate", "PROMOTE_CANARY",
                        "linear-candidate", "linear-candidate", "CANARY_PROMOTED", "SWITCH_TO_CANARY",
                        true, 1L, 0.7d, 0.0d, List.<String>of(), Map.<String, Object>of(),
                        Instant.now().toEpochMilli()));
        ModelPredictionClient client = org.mockito.Mockito.mock(ModelPredictionClient.class);
        when(client.predict(any(), eq("a".repeat(64)), any()))
                .thenReturn(Optional.of(new ModelPredictionClient.Prediction(
                        new BigDecimal("0.700000"), "a".repeat(64))));

        newScheduler(properties, client).runInference();

        ArgumentCaptor<List<ModelSignalRecord>> signals = listCaptor();
        verify(featureModelRepository).insertModelSignals(signals.capture());
        Assertions.assertEquals(2, signals.getValue().size());
        Assertions.assertTrue(signals.getValue().stream()
                .anyMatch(record -> "linear-candidate".equals(record.modelName())
                        && "BUY".equals(record.signal())
                        && new BigDecimal("0.700000").equals(record.score())));
        ArgumentCaptor<List<ActiveModelSignalRecord>> active = listCaptor();
        verify(featureModelRepository).insertActiveModelSignals(active.capture());
        Assertions.assertEquals("linear-candidate", active.getValue().getFirst().modelName());
        Assertions.assertEquals("BUY", active.getValue().getFirst().signal());
    }

    private RuleBasedSignalScheduler newScheduler(ModelProperties properties) {
        return newScheduler(properties, new ModelPredictionClient(null));
    }

    private RuleBasedSignalScheduler newScheduler(ModelProperties properties, ModelPredictionClient client) {
        return new RuleBasedSignalScheduler(featureModelRepository, properties, immediateCoordinator,
                modelGateMonitorService, client, new ModelVersionRegistry(properties));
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
                entry("source_window_start", windowStart), entry("source_window_end", ts),
                entry("closed_at", ts), entry("available_at", ts.plusSeconds(1)),
                entry("lookback_bars", 120), entry("feature_set_hash", "a".repeat(64)));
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
