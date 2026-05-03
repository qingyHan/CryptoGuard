package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.FeatureSnapshotRecord;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.analytics.TechnicalFeatureSnapshotCalculator;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * 从 1m K 线生成技术特征快照，落库 ads_feature_snapshot_1m。
 *
 * <p>
 * 这是 ADS 特征快照的轻量级补偿入口：由 Spring 调度协调器触发，读取 ClickHouse
 * DWS K 线并使用批量 INSERT 写入 ADS 表。主实时链路由 Flink streaming
 * {@code FeatureSnapshotJob} 消费 {@code crypto-kline} 并写入同一 ADS 表；
 * 历史回填由 {@code HistoryBackfillJob} 覆盖。
 * </p>
 */
@Slf4j
@Service
public class FeatureSnapshotScheduler {

    private static final String JOB_NAME = "feature-snapshot-build";
    private static final int RSI_PERIOD = 14;
    private static final int FAST_EMA_PERIOD = 12;
    private static final int SLOW_EMA_PERIOD = 26;
    private static final int TREND_EMA_PERIOD = 20;
    private static final BigDecimal TREND_UPPER_RATIO = new BigDecimal("1.0010");
    private static final BigDecimal TREND_LOWER_RATIO = new BigDecimal("0.9990");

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

        int lookbackBars = Math.max(40, modelProperties.getFeatureLookbackBars());
        List<String> timeframes = resolveFeatureTimeframes();
        List<FeatureSnapshotRecord> records = new ArrayList<>();

        for (String symbol : symbols) {
            for (String timeframe : timeframes) {
                try {
                    FeatureSnapshotRecord record = buildRecord(symbol, timeframe, lookbackBars);
                    if (record != null) {
                        records.add(record);
                    }
                } catch (Exception ex) {
                    log.warn("Build feature snapshot failed: symbol={}, timeframe={}, err={}",
                            symbol, timeframe, ex.getMessage());
                }
            }
        }

        if (!records.isEmpty()) {
            featureModelRepository.insertFeatureSnapshots(records);
            log.debug("Feature snapshot scheduler wrote {} records", records.size());
        }
    }

    private FeatureSnapshotRecord buildRecord(String symbol, String timeframe, int lookbackBars) {
        String stdSymbol = SymbolUtils.normalizeSymbol(symbol);
        if (stdSymbol == null || stdSymbol.isBlank()) {
            return null;
        }
        String safeTimeframe = normalizeTimeframe(timeframe);

        List<KlineData> klines = clickHouseRepository.queryCanonicalKlineData(stdSymbol, safeTimeframe, null, null, lookbackBars);
        if (klines == null || klines.size() < 30) {
            return null;
        }

        List<KlineData> ordered = new ArrayList<>(klines);
        ordered.sort(Comparator.comparing(KlineData::getOpenTime));
        KlineData latest = ordered.get(ordered.size() - 1);
        if (latest == null || latest.getOpenTime() == null) {
            return null;
        }

        LocalDateTime ts = latest.getOpenTime().withSecond(0).withNano(0);
        if (featureModelRepository.existsFeatureSnapshot(stdSymbol, safeTimeframe, ts)) {
            return null;
        }

        List<BigDecimal> closes = new ArrayList<>();
        for (KlineData kline : ordered) {
            if (kline != null && kline.getClose() != null && kline.getClose().compareTo(BigDecimal.ZERO) > 0) {
                closes.add(kline.getClose());
            }
        }
        if (closes.size() < 30) {
            return null;
        }

        BigDecimal rsi = TechnicalFeatureSnapshotCalculator.calculateRsi(closes, RSI_PERIOD);
        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, FAST_EMA_PERIOD, SLOW_EMA_PERIOD);
        String trend = TechnicalFeatureSnapshotCalculator.detectTrend(
                closes, TREND_EMA_PERIOD, TREND_UPPER_RATIO, TREND_LOWER_RATIO);
        if (rsi == null || macd == null) {
            return null;
        }

        BigDecimal volume = latest.getVolume() == null ? BigDecimal.ZERO : latest.getVolume();
        if (volume.compareTo(BigDecimal.ZERO) < 0) {
            volume = BigDecimal.ZERO;
        }

        LocalDateTime sourceWindowStart = ordered.get(0).getOpenTime() == null
                ? ts
                : ordered.get(0).getOpenTime().withSecond(0).withNano(0);
        String featureVersion = modelVersionRegistry.featureVersion(safeTimeframe);
        String featureSetHash = featureSetHash(stdSymbol, safeTimeframe, ts, featureVersion, lookbackBars, rsi, macd, volume, trend);

        return new FeatureSnapshotRecord(
                stdSymbol,
                safeTimeframe,
                ts,
                rsi.setScale(4, RoundingMode.HALF_UP),
                macd.setScale(6, RoundingMode.HALF_UP),
                volume.setScale(8, RoundingMode.HALF_UP),
                trend,
                featureVersion,
                sourceWindowStart,
                ts,
                lookbackBars,
                featureSetHash);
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

    private String featureSetHash(String stdSymbol,
            String timeframe,
            LocalDateTime ts,
            String featureVersion,
            int lookbackBars,
            BigDecimal rsi,
            BigDecimal macd,
            BigDecimal volume,
            String trend) {
        String payload = String.join("|",
                stdSymbol == null ? "" : stdSymbol,
                timeframe == null ? "" : timeframe,
                ts == null ? "" : ts.toString(),
                featureVersion == null ? "" : featureVersion,
                String.valueOf(lookbackBars),
                rsi == null ? "" : rsi.toPlainString(),
                macd == null ? "" : macd.toPlainString(),
                volume == null ? "" : volume.toPlainString(),
                trend == null ? "" : trend);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            return Integer.toHexString(payload.hashCode());
        }
    }
}
