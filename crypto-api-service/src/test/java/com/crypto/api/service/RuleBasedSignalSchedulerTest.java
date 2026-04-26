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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
    void runDriftMonitorShouldWriteBucketedDriftRecords() {
        ModelProperties properties = buildProperties();
        LocalDateTime bucketTs = floorToInterval(DateTimeUtil.nowUtc(), properties.getDriftIntervalMs());
        when(featureModelRepository.queryFeatureSnapshots(eq(List.of("BTC-USDT")), any(), any()))
                .thenReturn(buildDriftSnapshots(bucketTs));
        when(featureModelRepository.existsModelDrift("BTC-USDT", properties.getBaselineModelName(), bucketTs))
                .thenReturn(false);

        RuleBasedSignalScheduler scheduler = new RuleBasedSignalScheduler(
                featureModelRepository,
                properties,
                immediateCoordinator,
                modelGateMonitorService,
                new BaselineWeightProvider());

        scheduler.runDriftMonitor();

        ArgumentCaptor<List<ModelDriftRecord>> captor = ArgumentCaptor.forClass(List.class);
        verify(featureModelRepository).insertModelDrifts(captor.capture());
        List<ModelDriftRecord> records = captor.getValue();
        Assertions.assertNotNull(records);
        Assertions.assertEquals(1, records.size());
        Assertions.assertEquals(bucketTs, records.getFirst().ts());
        Assertions.assertEquals(properties.getBaselineModelName(), records.getFirst().modelName());
    }

    @Test
    void runDriftMonitorShouldSkipWhenBucketAlreadyExists() {
        ModelProperties properties = buildProperties();
        LocalDateTime bucketTs = floorToInterval(DateTimeUtil.nowUtc(), properties.getDriftIntervalMs());
        when(featureModelRepository.queryFeatureSnapshots(eq(List.of("BTC-USDT")), any(), any()))
                .thenReturn(buildDriftSnapshots(bucketTs));
        when(featureModelRepository.existsModelDrift("BTC-USDT", properties.getBaselineModelName(), bucketTs))
                .thenReturn(true);

        RuleBasedSignalScheduler scheduler = new RuleBasedSignalScheduler(
                featureModelRepository,
                properties,
                immediateCoordinator,
                modelGateMonitorService,
                new BaselineWeightProvider());

        scheduler.runDriftMonitor();

        verify(featureModelRepository, never()).insertModelDrifts(any());
    }

    @Test
    void runInferenceShouldWriteActiveSignalForGateSelectedCanary() {
        ModelProperties properties = buildProperties();
        properties.setFeatureLookbackBars(40);
        properties.setCanaryRatio(0.0);
        properties.setCanaryModelName("dl-v1");
        LocalDateTime latestTs = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                Map.of(
                        "std_symbol", "BTC-USDT",
                        "latest_ts", latestTs,
                        "rsi", 58.4d,
                        "macd", 0.82d,
                        "vol", 1200.0d,
                        "trend", "UP")));
        when(featureModelRepository.existsModelSignal("BTC-USDT", "stat-v1", latestTs)).thenReturn(false);
        when(featureModelRepository.existsModelSignal("BTC-USDT", "dl-v1", latestTs)).thenReturn(false);
        when(featureModelRepository.queryLatestActiveModelSignal("BTC-USDT", latestTs)).thenReturn(Map.of());
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                        "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 32L, 67.0d, 14.5d,
                        List.of("canary-outperforms-baseline"), Map.of("model_name", "dl-v1"), 1_713_600_000_000L));

        RuleBasedSignalScheduler scheduler = new RuleBasedSignalScheduler(
                featureModelRepository,
                properties,
                immediateCoordinator,
                modelGateMonitorService,
                new BaselineWeightProvider());

        scheduler.runInference();

        ArgumentCaptor<List<ModelSignalRecord>> rawCaptor = ArgumentCaptor.forClass(List.class);
        verify(featureModelRepository).insertModelSignals(rawCaptor.capture());
        List<ModelSignalRecord> rawSignals = rawCaptor.getValue();
        Assertions.assertEquals(2, rawSignals.size());
        Assertions.assertTrue(rawSignals.stream().anyMatch(item -> "stat-v1".equals(item.modelName())));
        Assertions.assertTrue(rawSignals.stream().anyMatch(item -> "dl-v1".equals(item.modelName())));

        ArgumentCaptor<List<ActiveModelSignalRecord>> activeCaptor = ArgumentCaptor.forClass(List.class);
        verify(featureModelRepository).insertActiveModelSignals(activeCaptor.capture());
        List<ActiveModelSignalRecord> activeSignals = activeCaptor.getValue();
        Assertions.assertEquals(1, activeSignals.size());
        Assertions.assertEquals("dl-v1", activeSignals.getFirst().modelName());
        Assertions.assertEquals("CANARY_PROMOTED", activeSignals.getFirst().gateStatus());
    }

    @Test
    void runInferenceShouldRewriteActiveSignalWhenGateChangesWithinSameBucket() {
        ModelProperties properties = buildProperties();
        properties.setCanaryRatio(0.0);
        properties.setCanaryModelName("dl-v1");
        LocalDateTime latestTs = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                neutralFeatureSnapshot(latestTs)));
        when(featureModelRepository.existsModelSignal("BTC-USDT", "stat-v1", latestTs)).thenReturn(false);
        when(featureModelRepository.existsModelSignal("BTC-USDT", "dl-v1", latestTs)).thenReturn(false);
        when(featureModelRepository.queryLatestActiveModelSignal("BTC-USDT", latestTs)).thenReturn(Map.of(
                "std_symbol", "BTC-USDT",
                "ts", latestTs,
                "model_name", "stat-v1",
                "signal", "HOLD",
                "score", new BigDecimal("0.500000"),
                "gate_status", "BASELINE_LOCKED",
                "gate_action", "KEEP_BASELINE",
                "recommendation_status", "KEEP_BASELINE",
                "updated_at", latestTs.minusSeconds(10)));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "PROMOTE_CANARY", "dl-v1", "dl-v1",
                        "CANARY_PROMOTED", "SWITCH_TO_CANARY", true, 32L, 67.0d, 14.5d,
                        List.of("canary-outperforms-baseline"), Map.of("model_name", "dl-v1"), 1_713_600_000_000L));

        RuleBasedSignalScheduler scheduler = new RuleBasedSignalScheduler(
                featureModelRepository,
                properties,
                immediateCoordinator,
                modelGateMonitorService,
                new BaselineWeightProvider());

        scheduler.runInference();

        ArgumentCaptor<List<ActiveModelSignalRecord>> activeCaptor = ArgumentCaptor.forClass(List.class);
        verify(featureModelRepository).insertActiveModelSignals(activeCaptor.capture());
        List<ActiveModelSignalRecord> activeSignals = activeCaptor.getValue();
        Assertions.assertEquals(1, activeSignals.size());
        Assertions.assertEquals("dl-v1", activeSignals.getFirst().modelName());
        Assertions.assertEquals("CANARY_PROMOTED", activeSignals.getFirst().gateStatus());
    }

    @Test
    void runInferenceShouldSkipActiveSignalWhenLatestVersionAlreadyMatches() {
        ModelProperties properties = buildProperties();
        LocalDateTime latestTs = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        when(featureModelRepository.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                neutralFeatureSnapshot(latestTs)));
        when(featureModelRepository.existsModelSignal("BTC-USDT", "stat-v1", latestTs)).thenReturn(false);
        when(featureModelRepository.queryLatestActiveModelSignal("BTC-USDT", latestTs)).thenReturn(Map.of(
                "std_symbol", "BTC-USDT",
                "ts", latestTs,
                "model_name", "stat-v1",
                "signal", "HOLD",
                "score", new BigDecimal("0.500000"),
                "gate_status", "BASELINE_LOCKED",
                "gate_action", "KEEP_BASELINE",
                "recommendation_status", "KEEP_BASELINE",
                "updated_at", latestTs.minusSeconds(10)));
        when(modelGateMonitorService.getCurrentOrEvaluateGate("BTC-USDT", 24)).thenReturn(
                new ModelGateMonitorService.ModelGateSnapshot(
                        "BTC-USDT", 72, "stat-v1", "dl-v1", "KEEP_BASELINE", "stat-v1", "stat-v1",
                        "BASELINE_LOCKED", "KEEP_BASELINE", true, 24L, 62.5d, 11.8d,
                        List.of("baseline-still-best"), Map.of("model_name", "stat-v1"), 1_713_600_000_000L));

        RuleBasedSignalScheduler scheduler = new RuleBasedSignalScheduler(
                featureModelRepository,
                properties,
                immediateCoordinator,
                modelGateMonitorService,
                new BaselineWeightProvider());

        scheduler.runInference();

        verify(featureModelRepository, never()).insertActiveModelSignals(any());
    }

    private ModelProperties buildProperties() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setCanaryRatio(0.0);
        properties.setDriftIntervalMs(3_600_000L);
        properties.setInferenceIntervalMs(60_000L);
        properties.getDrift().setWindowMinutes(10);
        properties.setBaselineModelName("stat-v1");
        properties.setCanaryModelName("dl-v1");
        return properties;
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

    private Map<String, Object> neutralFeatureSnapshot(LocalDateTime latestTs) {
        return Map.of(
                "std_symbol", "BTC-USDT",
                "latest_ts", latestTs,
                "rsi", 50.0d,
                "macd", 0.0d,
                "vol", 0.0d,
                "trend", "FLAT");
    }

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long safeIntervalMs = Math.max(60_000L, intervalMs);
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / safeIntervalMs) * safeIntervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE)
                .withNano(0);
    }
}
