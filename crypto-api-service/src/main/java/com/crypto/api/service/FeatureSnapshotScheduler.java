package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.common.analytics.TechnicalFeatureSnapshot;
import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 1m K 线生成技术特征快照，落库 ads_feature_snapshot_1m。
 *
 * <p>
 * 这是 ADS 特征快照的轻量级补偿入口：由 Spring 调度协调器触发，读取 ClickHouse
 * DWS K 线并使用批量 INSERT 写入 ADS 表。主实时链路由 Flink streaming
 * {@code FeatureSnapshotJob} 消费 {@code crypto-kline} 并写入同一 ADS 表。
 * 补偿仅面向当前闭合窗口；开发期合同变更后清理受影响数据并重新采集。
 * </p>
 */
@Slf4j
@Service
public class FeatureSnapshotScheduler {

    private static final String JOB_NAME = "feature-snapshot-build";
    private final ClickHouseRepository clickHouseRepository;
    private final FeatureModelRepository featureModelRepository;
    private final ModelProperties modelProperties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final ModelVersionRegistry modelVersionRegistry;

    public FeatureSnapshotScheduler(ClickHouseRepository clickHouseRepository,
            FeatureModelRepository featureModelRepository,
            ModelProperties modelProperties,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.clickHouseRepository = clickHouseRepository;
        this.featureModelRepository = featureModelRepository;
        this.modelProperties = modelProperties;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.modelVersionRegistry = new ModelVersionRegistry(modelProperties);
    }

    @Scheduled(fixedRateString = "${crypto.model.featureSnapshotIntervalMs:60000}")
    public void buildFeatureSnapshots() {
        scheduledJobCoordinator.run(JOB_NAME, this::buildFeatureSnapshotsInternal);
    }

    private void buildFeatureSnapshotsInternal() {
        if (!modelProperties.isEnabled() || !modelProperties.isFeatureSnapshotEnabled()) {
            return;
        }
        List<String> symbols = modelProperties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }

        int lookbackBars = modelProperties.getFeatureLookbackBars();
        List<String> timeframes = resolveFeatureTimeframes();
        List<TechnicalFeatureSnapshot> records = new ArrayList<>();
        Exception firstFailure = null;

        for (String symbol : symbols) {
            for (String timeframe : timeframes) {
                try {
                    TechnicalFeatureSnapshot record = buildRecord(symbol, timeframe, lookbackBars);
                    if (record != null) {
                        records.add(record);
                    }
                } catch (Exception ex) {
                    if (firstFailure == null) {
                        firstFailure = ex;
                    }
                    log.warn("Build feature snapshot failed: symbol={}, timeframe={}, type={}",
                            symbol, timeframe, ex.getClass().getSimpleName());
                }
            }
        }

        if (!records.isEmpty()) {
            featureModelRepository.insertFeatureSnapshots(records);
            log.debug("Feature snapshot scheduler wrote {} records", records.size());
        }
        if (firstFailure != null) {
            throw new IllegalStateException("Feature snapshot batch incomplete", firstFailure);
        }
    }

    private TechnicalFeatureSnapshot buildRecord(String symbol, String timeframe, int configuredLookback) {
        String stdSymbol = SymbolUtils.normalizeSymbol(symbol);
        if (stdSymbol == null || stdSymbol.isBlank()) {
            throw new IllegalArgumentException("Feature symbol is required");
        }
        String normalizedTimeframe = normalizeTimeframe(timeframe);
        int lookback = TechnicalFeatureSnapshotFactory.lookbackBars(normalizedTimeframe, configuredLookback);
        List<KlineData> candles = clickHouseRepository.queryCanonicalKlineData(
                stdSymbol, normalizedTimeframe, null, null, lookback);
        var result = TechnicalFeatureSnapshotFactory.build(candles, normalizedTimeframe, configuredLookback,
                modelVersionRegistry.featureVersion(), LocalDateTime.now(java.time.ZoneOffset.UTC));
        if (result.outcome() == TechnicalFeatureSnapshotFactory.Outcome.INSUFFICIENT_HISTORY) return null;
        if (result.outcome() != TechnicalFeatureSnapshotFactory.Outcome.READY) {
            throw new IllegalStateException("Feature inputs rejected: " + result.outcome());
        }
        TechnicalFeatureSnapshot snapshot = result.snapshot().orElseThrow();
        if (!stdSymbol.equals(snapshot.stdSymbol())) throw new IllegalStateException("Feature source returned another symbol");
        return featureModelRepository.isFeaturePublished(snapshot) ? null : snapshot;
    }

    private List<String> resolveFeatureTimeframes() {
        List<String> configured = modelProperties.getFeatureTimeframes();
        if (configured == null || configured.isEmpty()) {
            return List.of("1m", "5m", "15m", "1h");
        }
        return configured.stream()
                .map(this::normalizeTimeframe)
                .filter(timeframe -> !timeframe.isBlank())
                .distinct()
                .toList();
    }

    private String normalizeTimeframe(String timeframe) {
        if (timeframe == null || timeframe.isBlank()) {
            return "1m";
        }
        return timeframe.trim();
    }

}
