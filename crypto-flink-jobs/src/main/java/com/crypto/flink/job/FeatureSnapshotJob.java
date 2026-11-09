package com.crypto.flink.job;

import com.crypto.common.analytics.TechnicalFeatureSnapshotCalculator;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.SymbolUtils;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.model.FeatureSnapshot;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.sink.FeatureSnapshotClickHouseSink;
import com.crypto.flink.schema.KafkaDecodedSource;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Streaming writer for {@code ads_feature_snapshot_1m}.
 *
 * <p>The job consumes realtime Kline records from {@code crypto-kline}, keeps a
 * bounded per-symbol/timeframe lookback window in Flink state, calculates the
 * shared technical feature set, and writes the full ADS feature contract to
 * ClickHouse.</p>
 */
@Slf4j
public class FeatureSnapshotJob {

    static final int MIN_REQUIRED_BARS = 30;
    static final int MODEL_WINDOW_BARS = 120;
    static final int RSI_PERIOD = 14;
    static final int FAST_EMA_PERIOD = 12;
    static final int SLOW_EMA_PERIOD = 26;
    static final int TREND_EMA_PERIOD = 20;
    static final BigDecimal TREND_UPPER_RATIO = new BigDecimal("1.0010");
    static final BigDecimal TREND_LOWER_RATIO = new BigDecimal("0.9990");
    static final String FEATURE_SPEC_DIGEST = "836f7d75621701789876f9cb1bf5dcda7d5b91e83f79535d8514e00b1cfde3f5";

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String kafkaGroupId = params.get("kafka.group.id", "flink-feature-snapshot");
        String kafkaStartingOffsets = params.get("kafka.starting.offsets", "latest");
        String klineSourceTopic = params.get("kline.source.topic", KafkaTopics.CRYPTO_KLINE);
        String clickhouseUrl = params.get("clickhouse.url",
                "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);
        int lookbackBars = Math.max(MIN_REQUIRED_BARS, params.getInt("feature.lookback.bars", 120));
        String featureVersion = params.get("feature.version", "technical-1m");
        Set<String> enabledTimeframes = parseTimeframes(params.get("feature.timeframes", "1m"));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        KafkaSource<DecodedKafkaRecord<KlineData>> source =
                KafkaSource.<DecodedKafkaRecord<KlineData>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(klineSourceTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(
                        KlineData.class, "v1.kline-data"))
                .build();

        log.info("FeatureSnapshotJob starting: sourceTopic={}, timeframes={}, lookbackBars={}",
                klineSourceTopic, enabledTimeframes, lookbackBars);

        DataStream<KlineData> klineStream = KafkaDecodedSource.read(env,
                        source,
                        WatermarkStrategy.<KlineData>forBoundedOutOfOrderness(
                                        Duration.ofSeconds(10))
                                .withTimestampAssigner((event, timestamp) -> eventTimeMillis(event))
                                .withIdleness(Duration.ofSeconds(30)),
                        "Kline Kafka Source", kafkaServers, "feature-kline-malformed", KlineData.class);

        SingleOutputStreamOperator<FeatureSnapshot> snapshots = klineStream
                .filter(Objects::nonNull)
                .filter(KlineData::isValid)
                .filter(kline -> enabledTimeframes.contains(normalizeTimeframe(kline.getInterval())))
                .keyBy(FeatureSnapshotJob::snapshotKey)
                .process(new FeatureSnapshotProcessFunction(lookbackBars, featureVersion))
                .returns(TypeInformation.of(FeatureSnapshot.class))
                .name("Feature Snapshot Builder");

        snapshots
                .sinkTo(new FeatureSnapshotClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("ADS Feature Snapshot ClickHouse Sink");

        env.execute("Feature Snapshot Job");
    }

    static String snapshotKey(KlineData kline) {
        String symbol = SymbolUtils.normalizeSymbol(kline == null ? null : kline.getSymbol());
        return (symbol == null ? "" : symbol) + "|" + normalizeTimeframe(kline == null ? null : kline.getInterval());
    }

    static FeatureSnapshot toFeatureSnapshot(List<KlineData> klines, int lookbackBars, String baseFeatureVersion) {
        if (klines == null || klines.isEmpty()) {
            return null;
        }

        List<KlineData> ordered = klines.stream()
                .filter(FeatureSnapshotJob::isUsableKline)
                .sorted(Comparator.comparing(FeatureSnapshotJob::normalizedOpenTime))
                .toList();
        if (ordered.size() < MIN_REQUIRED_BARS) {
            return null;
        }

        KlineData latest = ordered.get(ordered.size() - 1);
        String stdSymbol = SymbolUtils.normalizeSymbol(latest.getSymbol());
        if (stdSymbol == null || stdSymbol.isBlank()) {
            return null;
        }

        String timeframe = normalizeTimeframe(latest.getInterval());
        List<KlineData> continuous = continuousSuffix(ordered, timeframe);
        if (continuous.size() < MIN_REQUIRED_BARS) {
            return null;
        }
        if ("1m".equals(timeframe) && continuous.size() < MODEL_WINDOW_BARS) {
            return null;
        }
        int minimumWindow = "1m".equals(timeframe) ? MODEL_WINDOW_BARS : MIN_REQUIRED_BARS;
        int safeLookback = Math.max(minimumWindow, lookbackBars);
        List<KlineData> window = continuous.subList(
                Math.max(0, continuous.size() - safeLookback),
                continuous.size());
        latest = window.get(window.size() - 1);
        LocalDateTime ts = normalizedOpenTime(latest);
        List<BigDecimal> closes = window.stream()
                .map(KlineData::getClose)
                .filter(close -> close != null && close.compareTo(BigDecimal.ZERO) > 0)
                .toList();
        if (closes.size() < MIN_REQUIRED_BARS) {
            return null;
        }

        BigDecimal rsi = TechnicalFeatureSnapshotCalculator.calculateRsi(closes, RSI_PERIOD);
        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, FAST_EMA_PERIOD, SLOW_EMA_PERIOD);
        BigDecimal macdRatio = "1m".equals(timeframe)
                ? TechnicalFeatureSnapshotCalculator.calculateMacdRatio(closes, FAST_EMA_PERIOD, SLOW_EMA_PERIOD)
                : null;
        BigDecimal realizedVolatility20 = "1m".equals(timeframe)
                ? TechnicalFeatureSnapshotCalculator.calculateRealizedVolatility(closes, 20)
                : null;
        if (rsi == null || macd == null || ("1m".equals(timeframe)
                && (macdRatio == null || realizedVolatility20 == null))) {
            return null;
        }
        String trend = TechnicalFeatureSnapshotCalculator.detectTrend(
                closes, TREND_EMA_PERIOD, TREND_UPPER_RATIO, TREND_LOWER_RATIO);
        BigDecimal volume = safeScale(latest.getVolume(), 8);
        String featureVersion = resolveFeatureVersion(baseFeatureVersion, timeframe);
        int actualLookbackBars = window.size();
        LocalDateTime closedAt = normalizedCloseTime(latest, timeframe);
        if (closedAt == null) {
            return null;
        }
        LocalDateTime availableAt = LocalDateTime.now(java.time.ZoneOffset.UTC);
        if (availableAt.isBefore(closedAt)) {
            availableAt = closedAt;
        }
        String featureSetHash = featureSetHash(
                stdSymbol, timeframe, ts, featureVersion, actualLookbackBars, rsi, macd, volume,
                macdRatio, realizedVolatility20, trend, closedAt);

        return FeatureSnapshot.builder()
                .stdSymbol(stdSymbol)
                .timeframe(timeframe)
                .ts(ts)
                .rsi(rsi.setScale(4, RoundingMode.HALF_UP))
                .macd(macd.setScale(6, RoundingMode.HALF_UP))
                .vol(volume)
                .macdRatio(macdRatio == null ? null : macdRatio.setScale(10, RoundingMode.HALF_UP))
                .realizedVolatility20(realizedVolatility20 == null
                        ? null : realizedVolatility20.setScale(10, RoundingMode.HALF_UP))
                .trend(trend)
                .featureVersion(featureVersion)
                .sourceWindowStart(normalizedOpenTime(window.get(0)))
                .sourceWindowEnd(closedAt)
                .lookbackBars(actualLookbackBars)
                .featureSetHash(featureSetHash)
                .closedAt(closedAt)
                .availableAt(availableAt)
                .featureSpecDigest("1m".equals(timeframe) ? FEATURE_SPEC_DIGEST : "")
                .build();
    }

    static Set<String> parseTimeframes(String raw) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        String value = raw == null || raw.isBlank() ? "1m" : raw;
        for (String candidate : value.split(",")) {
            String timeframe = normalizeTimeframe(candidate);
            if (!timeframe.isBlank()) {
                result.add(timeframe);
            }
        }
        if (result.isEmpty()) {
            result.add("1m");
        }
        return result;
    }

    static String resolveFeatureVersion(String baseFeatureVersion, String timeframe) {
        String base = baseFeatureVersion == null || baseFeatureVersion.isBlank()
                ? "technical-1m"
                : baseFeatureVersion.trim();
        String safeTimeframe = normalizeTimeframe(timeframe);
        if ("1m".equalsIgnoreCase(safeTimeframe)) {
            return base;
        }
        if (base.endsWith("-1m")) {
            return base.substring(0, base.length() - 2) + safeTimeframe;
        }
        if (base.contains("-1m-")) {
            return base.replace("-1m-", "-" + safeTimeframe + "-");
        }
        return base + "." + safeTimeframe;
    }

    static String normalizeTimeframe(String timeframe) {
        return timeframe == null || timeframe.isBlank() ? "1m" : timeframe.trim();
    }

    static LocalDateTime normalizedOpenTime(KlineData kline) {
        LocalDateTime ts = kline.getOpenTime() != null ? kline.getOpenTime() : kline.getCloseTime();
        return ts == null ? null : ts.withSecond(0).withNano(0);
    }

    static LocalDateTime normalizedCloseTime(KlineData kline, String timeframe) {
        if (kline == null) {
            return null;
        }
        LocalDateTime close = kline.getCloseTime();
        if (close == null && kline.getOpenTime() != null) {
            Duration interval = timeframeDuration(timeframe);
            close = interval == null ? null : kline.getOpenTime().plus(interval);
        }
        return close == null ? null : close.withNano(0);
    }

    private static LocalDateTime normalizedCloseTimeFromOpen(LocalDateTime openTime, String timeframe) {
        if (openTime == null) {
            return null;
        }
        Duration interval = timeframeDuration(timeframe);
        return interval == null ? null : openTime.plus(interval).withSecond(0).withNano(0);
    }

    static List<KlineData> continuousSuffix(List<KlineData> ordered, String timeframe) {
        if (ordered == null || ordered.isEmpty()) {
            return List.of();
        }
        Duration interval = timeframeDuration(timeframe);
        if (interval == null || interval.isZero() || interval.isNegative()) {
            return List.of();
        }
        int start = ordered.size() - 1;
        for (int i = ordered.size() - 1; i > 0; i--) {
            LocalDateTime current = normalizedOpenTime(ordered.get(i));
            LocalDateTime previous = normalizedOpenTime(ordered.get(i - 1));
            if (current == null || previous == null || !previous.plus(interval).equals(current)) {
                break;
            }
            start = i - 1;
        }
        return ordered.subList(start, ordered.size());
    }

    private static Duration timeframeDuration(String timeframe) {
        String normalized = normalizeTimeframe(timeframe).toLowerCase(java.util.Locale.ROOT);
        try {
            if (normalized.endsWith("m")) {
                return Duration.ofMinutes(Long.parseLong(normalized.substring(0, normalized.length() - 1)));
            }
            if (normalized.endsWith("h")) {
                return Duration.ofHours(Long.parseLong(normalized.substring(0, normalized.length() - 1)));
            }
            if (normalized.endsWith("d")) {
                return Duration.ofDays(Long.parseLong(normalized.substring(0, normalized.length() - 1)));
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        return null;
    }

    private static boolean isUsableKline(KlineData kline) {
        return kline != null
                && kline.isValid()
                && normalizedOpenTime(kline) != null
                && kline.getClose() != null
                && kline.getClose().compareTo(BigDecimal.ZERO) > 0;
    }

    private static long eventTimeMillis(KlineData event) {
        LocalDateTime ts = event == null ? null : normalizedOpenTime(event);
        if (ts == null) {
            return System.currentTimeMillis();
        }
        return com.crypto.common.utils.DateTimeUtil.utcDateTimeToInstant(ts).toEpochMilli();
    }

    private static BigDecimal safeScale(BigDecimal value, int scale) {
        BigDecimal safe = value == null || value.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : value;
        return safe.setScale(scale, RoundingMode.HALF_UP);
    }

    private static String featureSetHash(String stdSymbol,
            String timeframe,
            LocalDateTime ts,
            String featureVersion,
            int lookbackBars,
            BigDecimal rsi,
            BigDecimal macd,
            BigDecimal volume,
            BigDecimal macdRatio,
            BigDecimal realizedVolatility20,
            String trend,
            LocalDateTime closedAt) {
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
                FEATURE_SPEC_DIGEST);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            return Integer.toHexString(payload.hashCode());
        }
    }

    static class FeatureSnapshotProcessFunction
            extends KeyedProcessFunction<String, KlineData, FeatureSnapshot> {

        private static final long serialVersionUID = 1L;

        private final int lookbackBars;
        private final String featureVersion;
        // 改用 MapState<openTimeMs, KlinePoint>，避免 ValueState<List> 全量回写
        // 引起 RocksDB IO 瓶颈；按时间戳天然去重，put/remove 是 O(log N)。
        private transient org.apache.flink.api.common.state.MapState<Long, KlinePoint> windowState;

        FeatureSnapshotProcessFunction(int lookbackBars, String featureVersion) {
            this.lookbackBars = Math.max(MIN_REQUIRED_BARS, lookbackBars);
            this.featureVersion = featureVersion;
        }

        @Override
        public void open(OpenContext openContext) {
            org.apache.flink.api.common.state.MapStateDescriptor<Long, KlinePoint> desc =
                    new org.apache.flink.api.common.state.MapStateDescriptor<>(
                            "feature-snapshot-window-map",
                            TypeInformation.of(Long.class),
                            TypeInformation.of(KlinePoint.class));
            // 7 天 TTL，避免下线 symbol 状态永驻
            desc.enableTimeToLive(org.apache.flink.api.common.state.StateTtlConfig
                    .newBuilder(Duration.ofDays(7))
                    .setUpdateType(org.apache.flink.api.common.state.StateTtlConfig
                            .UpdateType.OnCreateAndWrite)
                    .cleanupInRocksdbCompactFilter(1000)
                    .build());
            windowState = getRuntimeContext().getMapState(desc);
        }

        @Override
        public void processElement(KlineData kline, Context context, Collector<FeatureSnapshot> out) throws Exception {
            if (!isUsableKline(kline)) {
                return;
            }
            LocalDateTime openTime = normalizedOpenTime(kline);
            long key = openTime.atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            String symbol = SymbolUtils.normalizeSymbol(kline.getSymbol());
            String timeframe = normalizeTimeframe(kline.getInterval());
            if (!replaces(windowState.get(key), kline)) {
                // C-06：同一根 K 线的旧版迟到，不覆盖已收到的修正版，也不重新计算
                return;
            }
            windowState.put(key, KlinePoint.from(kline, symbol, timeframe, openTime));

            // 收集所有 entries 排序；超出 lookback 则删除最早。
            // 对热门 symbol，一次性遍历 ~lookbackBars 个条目，开销远小于全 List 回写。
            java.util.TreeMap<Long, KlinePoint> ordered = new java.util.TreeMap<>();
            for (Map.Entry<Long, KlinePoint> e : windowState.entries()) {
                ordered.put(e.getKey(), e.getValue());
            }
            int safeMaxSize = Math.max(MIN_REQUIRED_BARS, lookbackBars);
            while (ordered.size() > safeMaxSize) {
                Map.Entry<Long, KlinePoint> first = ordered.firstEntry();
                ordered.remove(first.getKey());
                windowState.remove(first.getKey());
            }

            List<KlineData> klines = new ArrayList<>(ordered.size());
            for (KlinePoint p : ordered.values()) {
                klines.add(KlineData.builder()
                        .symbol(p.getSymbol())
                        .interval(p.getTimeframe())
                        .openTime(p.getOpenTime())
                        .closeTime(p.getCloseTime())
                        .open(p.getOpen())
                        .high(p.getHigh())
                        .low(p.getLow())
                        .close(p.getClose())
                        .volume(p.getVolume())
                        .quoteVolume(p.getQuoteVolume())
                        .trades(p.getTrades())
                        .build());
            }
            FeatureSnapshot snapshot = toFeatureSnapshot(klines, lookbackBars, featureVersion);
            if (snapshot != null) {
                out.collect(snapshot);
            }
        }
    }

    /**
     * 同一根 K 线的候选是否取代已有值（C-06），与 CepRuleRuntimeJob 同一口径：按 insertTime 取新；
     * 两个都没有版本时保持首次到达；没有版本的迟到值不覆盖已有版本的修正。
     */
    static boolean replaces(KlinePoint existing, KlineData candidate) {
        if (existing == null) {
            return true;
        }
        if (candidate.getInsertTime() == null) {
            return false;
        }
        return existing.getInsertTime() == null || candidate.getInsertTime().isAfter(existing.getInsertTime());
    }

    public static class FeatureWindow implements Serializable {

        private static final long serialVersionUID = 1L;

        private List<KlinePoint> points = new ArrayList<>();

        public List<KlinePoint> getPoints() {
            return points;
        }

        public void setPoints(List<KlinePoint> points) {
            this.points = points == null ? new ArrayList<>() : points;
        }

        void add(KlineData kline, int maxSize) {
            if (!isUsableKline(kline)) {
                return;
            }
            LocalDateTime ts = normalizedOpenTime(kline);
            String symbol = SymbolUtils.normalizeSymbol(kline.getSymbol());
            String timeframe = normalizeTimeframe(kline.getInterval());
            KlinePoint existing = points.stream()
                    .filter(point -> Objects.equals(point.getOpenTime(), ts))
                    .findFirst()
                    .orElse(null);
            if (!replaces(existing, kline)) {
                return;
            }
            points.removeIf(point -> Objects.equals(point.getOpenTime(), ts));
            points.add(KlinePoint.from(kline, symbol, timeframe, ts));
            points.sort(Comparator.comparing(KlinePoint::getOpenTime));
            int safeMaxSize = Math.max(MIN_REQUIRED_BARS, maxSize);
            while (points.size() > safeMaxSize) {
                points.remove(0);
            }
        }

        List<KlineData> toKlines() {
            List<KlineData> result = new ArrayList<>();
            for (KlinePoint point : points) {
                result.add(KlineData.builder()
                        .symbol(point.getSymbol())
                        .interval(point.getTimeframe())
                        .openTime(point.getOpenTime())
                        .closeTime(point.getCloseTime() == null
                                ? normalizedCloseTimeFromOpen(point.getOpenTime(), point.getTimeframe())
                                : point.getCloseTime())
                        .open(point.getOpen())
                        .high(point.getHigh())
                        .low(point.getLow())
                        .close(point.getClose())
                        .volume(point.getVolume())
                        .quoteVolume(point.getQuoteVolume())
                        .trades(point.getTrades())
                        .build());
            }
            return result;
        }
    }

    public static class KlinePoint implements Serializable {

        private static final long serialVersionUID = 1L;

        private String symbol;
        private String timeframe;
        private LocalDateTime openTime;
        private LocalDateTime closeTime;
        private BigDecimal close;
        private BigDecimal volume;
        private BigDecimal open;
        private BigDecimal high;
        private BigDecimal low;
        private BigDecimal quoteVolume;
        private Integer trades;
        /** 该版本 K 线的写入时间（C-06 版本比较）；旧数据没有为 null。 */
        private LocalDateTime insertTime;

        public KlinePoint() {
        }

        KlinePoint(String symbol, String timeframe, LocalDateTime openTime, BigDecimal close, BigDecimal volume,
                LocalDateTime closeTime) {
            this.symbol = symbol;
            this.timeframe = timeframe;
            this.openTime = openTime;
            this.close = close;
            this.volume = volume;
            this.closeTime = closeTime;
        }

        static KlinePoint from(KlineData kline, String symbol, String timeframe, LocalDateTime openTime) {
            KlinePoint point = new KlinePoint(symbol, timeframe, openTime, kline.getClose(), kline.getVolume(),
                    kline.getCloseTime());
            point.open = kline.getOpen();
            point.high = kline.getHigh();
            point.low = kline.getLow();
            point.quoteVolume = kline.getQuoteVolume();
            point.trades = kline.getTrades();
            point.insertTime = kline.getInsertTime();
            return point;
        }

        KlinePoint(String symbol, String timeframe, LocalDateTime openTime, BigDecimal close, BigDecimal volume) {
            this(symbol, timeframe, openTime, close, volume, null);
        }

        public String getSymbol() {
            return symbol;
        }

        public LocalDateTime getInsertTime() {
            return insertTime;
        }

        public void setInsertTime(LocalDateTime insertTime) {
            this.insertTime = insertTime;
        }

        public void setSymbol(String symbol) {
            this.symbol = symbol;
        }

        public String getTimeframe() {
            return timeframe;
        }

        public void setTimeframe(String timeframe) {
            this.timeframe = timeframe;
        }

        public LocalDateTime getOpenTime() {
            return openTime;
        }

        public void setOpenTime(LocalDateTime openTime) {
            this.openTime = openTime;
        }

        public LocalDateTime getCloseTime() {
            return closeTime;
        }

        public void setCloseTime(LocalDateTime closeTime) {
            this.closeTime = closeTime;
        }

        public BigDecimal getClose() {
            return close;
        }

        public void setClose(BigDecimal close) {
            this.close = close;
        }

        public BigDecimal getVolume() {
            return volume;
        }

        public void setVolume(BigDecimal volume) {
            this.volume = volume;
        }

        public BigDecimal getOpen() { return open; }
        public void setOpen(BigDecimal open) { this.open = open; }
        public BigDecimal getHigh() { return high; }
        public void setHigh(BigDecimal high) { this.high = high; }
        public BigDecimal getLow() { return low; }
        public void setLow(BigDecimal low) { this.low = low; }
        public BigDecimal getQuoteVolume() { return quoteVolume; }
        public void setQuoteVolume(BigDecimal quoteVolume) { this.quoteVolume = quoteVolume; }
        public Integer getTrades() { return trades; }
        public void setTrades(Integer trades) { this.trades = trades; }
    }
}
