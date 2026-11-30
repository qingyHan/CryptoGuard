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
import java.time.ZoneOffset;
import java.time.Duration;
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
    private static final int MODEL_WINDOW_BARS = 120;
    private static final String FEATURE_SPEC_DIGEST = SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST;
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

        int lookbackBars = Math.max(MODEL_WINDOW_BARS, modelProperties.getFeatureLookbackBars());
        List<String> timeframes = resolveFeatureTimeframes();
        List<FeatureSnapshotRecord> records = new ArrayList<>();
        Exception firstFailure = null;

        for (String symbol : symbols) {
            for (String timeframe : timeframes) {
                try {
                    FeatureSnapshotRecord record = buildRecord(symbol, timeframe, lookbackBars);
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

    private FeatureSnapshotRecord buildRecord(String symbol, String timeframe, int lookbackBars) {
        String stdSymbol = SymbolUtils.normalizeSymbol(symbol);
        if (stdSymbol == null || stdSymbol.isBlank()) {
            return null;
        }
        String safeTimeframe = normalizeTimeframe(timeframe);

        List<KlineData> klines = clickHouseRepository.queryCanonicalKlineData(stdSymbol, safeTimeframe, null, null, lookbackBars);
        if (klines == null || klines.size() < MODEL_WINDOW_BARS) {
            return null;
        }

        List<KlineData> ordered = new ArrayList<>(klines);
        ordered.sort(Comparator.comparing(KlineData::getOpenTime));
        // 学习型模型的正式输入固定为最近 120 根 1m K 线；查询可以多取数据，
        // 但不能把更长窗口的统计值标记成同一份模型特征契约。
        if ("1m".equals(safeTimeframe) && ordered.size() > MODEL_WINDOW_BARS) {
            ordered = new ArrayList<>(ordered.subList(ordered.size() - MODEL_WINDOW_BARS, ordered.size()));
        }
        KlineData latest = ordered.get(ordered.size() - 1);
        if (latest == null || latest.getOpenTime() == null) {
            return null;
        }

        if (!isContinuousClosedWindow(ordered, safeTimeframe)) {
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

        BigDecimal latestClose = latest.getClose();
        BigDecimal macdRatio = latestClose == null || latestClose.compareTo(BigDecimal.ZERO) <= 0
                ? null
                : macd.divide(latestClose, 16, RoundingMode.HALF_UP);
        BigDecimal realizedVolatility20 = calculateRealizedVolatility20(closes);
        if ("1m".equals(safeTimeframe) && (macdRatio == null || realizedVolatility20 == null)) {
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
        String featureSpecDigest = "1m".equals(safeTimeframe) ? FEATURE_SPEC_DIGEST : "";
        LocalDateTime closedAt = latest.getCloseTime();
        LocalDateTime availableAt = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        String featureSetHash = featureSetHash(stdSymbol, safeTimeframe, ts, featureVersion,
                ordered.size(), rsi, macd, volume, trend, macdRatio, realizedVolatility20,
                closedAt, featureSpecDigest);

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
                closedAt == null ? ts : closedAt,
                ordered.size(),
                featureSetHash,
                macdRatio == null ? null : macdRatio.setScale(10, RoundingMode.HALF_UP),
                realizedVolatility20 == null ? null : realizedVolatility20.setScale(10, RoundingMode.HALF_UP),
                closedAt,
                availableAt,
                featureSpecDigest);
    }

    private boolean isContinuousClosedWindow(List<KlineData> ordered, String timeframe) {
        Duration expectedStep = timeframeDuration(timeframe);
        if (expectedStep == null || ordered.size() < MODEL_WINDOW_BARS) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        KlineData previous = null;
        for (KlineData current : ordered) {
            if (current == null || current.getOpenTime() == null || current.getCloseTime() == null
                    || current.getClose() == null || current.getClose().compareTo(BigDecimal.ZERO) <= 0
                    || current.getCloseTime().isAfter(now)) {
                return false;
            }
            if (previous != null && !current.getOpenTime().equals(previous.getOpenTime().plus(expectedStep))) {
                return false;
            }
            previous = current;
        }
        return true;
    }

    private Duration timeframeDuration(String timeframe) {
        return switch (timeframe) {
            case "1m" -> Duration.ofMinutes(1);
            case "5m" -> Duration.ofMinutes(5);
            case "15m" -> Duration.ofMinutes(15);
            case "1h" -> Duration.ofHours(1);
            default -> null;
        };
    }

    private BigDecimal calculateRealizedVolatility20(List<BigDecimal> closes) {
        if (closes == null || closes.size() < 21) {
            return null;
        }
        int start = closes.size() - 21;
        double[] returns = new double[20];
        for (int i = 0; i < returns.length; i++) {
            BigDecimal previous = closes.get(start + i);
            BigDecimal current = closes.get(start + i + 1);
            if (previous == null || current == null || previous.signum() <= 0 || current.signum() <= 0) {
                return null;
            }
            returns[i] = Math.log(current.doubleValue() / previous.doubleValue());
            if (!Double.isFinite(returns[i])) {
                return null;
            }
        }
        double mean = 0.0d;
        for (double value : returns) {
            mean += value;
        }
        mean /= returns.length;
        double variance = 0.0d;
        for (double value : returns) {
            double delta = value - mean;
            variance += delta * delta;
        }
        return BigDecimal.valueOf(Math.sqrt(variance / returns.length));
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
            String trend,
            BigDecimal macdRatio,
            BigDecimal realizedVolatility20,
            LocalDateTime closedAt,
            String featureSpecDigest) {
        String payload = String.join("|",
                stdSymbol == null ? "" : stdSymbol,
                timeframe == null ? "" : timeframe,
                ts == null ? "" : ts.toString(),
                featureVersion == null ? "" : featureVersion,
                String.valueOf(lookbackBars),
                rsi == null ? "" : rsi.toPlainString(),
                macd == null ? "" : macd.toPlainString(),
                volume == null ? "" : volume.toPlainString(),
                macdRatio == null ? "" : macdRatio.toPlainString(),
                realizedVolatility20 == null ? "" : realizedVolatility20.toPlainString(),
                trend == null ? "" : trend,
                closedAt == null ? "" : closedAt.toString(),
                featureSpecDigest == null ? "" : featureSpecDigest);
        return sha256(payload);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is required for feature identity", ex);
        }
    }
}
