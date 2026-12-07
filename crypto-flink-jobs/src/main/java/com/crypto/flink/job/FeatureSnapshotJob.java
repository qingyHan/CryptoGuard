package com.crypto.flink.job;

import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.KlineData;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.model.FeatureSnapshot;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.FeatureSnapshotClickHouseSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.StateTtlConfig;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.metrics.Counter;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import org.apache.kafka.clients.consumer.ConsumerConfig;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Streaming adapter for the common measured feature contract. */
@Slf4j
public class FeatureSnapshotJob {

    public static void main(String[] args) throws Exception {
        ParameterTool params = ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String groupId = params.get("kafka.group.id", "flink-feature-snapshot");
        String offsets = params.get("kafka.starting.offsets", "latest");
        String topic = params.get("kline.source.topic", KafkaTopics.CRYPTO_KLINE);
        String clickhouseUrl = params.get("clickhouse.url",
                "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String password = FlinkJobParameterUtils.resolveClickHousePassword(params);
        int lookback = params.getInt("feature.lookback.bars", TechnicalFeatureSnapshotFactory.MODEL_WINDOW_BARS);
        String version = params.get("feature.version", "technical-1m");
        Set<String> timeframes = parseTimeframes(params.get("feature.timeframes", "1m"));
        for (String timeframe : timeframes) {
            TechnicalFeatureSnapshotFactory.featureVersion(version, timeframe, lookback);
        }

        StreamExecutionEnvironment environment = StreamExecutionEnvironment.getExecutionEnvironment();
        environment.getConfig().setGlobalJobParameters(params);
        environment.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(environment, params);
        KafkaSource<DecodedKafkaRecord<KlineData>> source = KafkaSource.<DecodedKafkaRecord<KlineData>>builder()
                .setBootstrapServers(kafkaServers).setTopics(topic).setGroupId(groupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(offsets))
                .setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                .setDeserializer(JsonKafkaRecordDeserializationSchema.canonicalKlines()).build();
        DataStream<KlineData> candles = KafkaDecodedSource.read(environment, source,
                WatermarkStrategy.<KlineData>forBoundedOutOfOrderness(Duration.ofSeconds(10))
                        .withTimestampAssigner((bar, previous) -> eventTimeMillis(bar))
                        .withIdleness(Duration.ofSeconds(30)),
                "Canonical Kline Source", kafkaServers, "feature-kline-malformed", KlineData.class);
        candles.filter(bar -> timeframes.contains(bar.getInterval()))
                .keyBy(FeatureSnapshotJob::snapshotKey)
                .process(new FeatureSnapshotProcessFunction(lookback, version))
                .returns(TypeInformation.of(FeatureSnapshot.class)).name("Measured Feature Builder")
                .sinkTo(new FeatureSnapshotClickHouseSink(clickhouseUrl, password)).name("Feature Fact Sink");
        log.info("FeatureSnapshotJob starting: topic={}, timeframes={}, configuredLookback={}", topic, timeframes, lookback);
        environment.execute("Feature Snapshot Job");
    }

    static String snapshotKey(KlineData bar) {
        return bar.getSymbol() + "|" + bar.getInterval();
    }

    static long eventTimeMillis(KlineData bar) {
        return DateTimeUtil.utcDateTimeToTimestamp(bar.getCloseTime());
    }

    static Set<String> parseTimeframes(String raw) {
        Set<String> result = new LinkedHashSet<>();
        for (String value : (raw == null || raw.isBlank() ? "1m" : raw).split(",", -1)) {
            String timeframe = value.trim().toLowerCase(Locale.ROOT);
            if (TechnicalFeatureSnapshotFactory.timeframeDuration(timeframe) == null) {
                throw new IllegalArgumentException("Feature timeframe is invalid");
            }
            result.add(timeframe);
        }
        return result;
    }

    static final class FeatureSnapshotProcessFunction extends KeyedProcessFunction<String, KlineData, FeatureSnapshot> {
        private static final long serialVersionUID = 1L;
        private final int configuredLookback;
        private final String featureVersion;
        private final Clock clock;
        private transient MapState<Long, KlineData> window;
        private transient EnumMap<TechnicalFeatureSnapshotFactory.Outcome, Counter> outcomes;
        private transient Counter outsideWindow;

        FeatureSnapshotProcessFunction(int configuredLookback, String featureVersion) {
            this(configuredLookback, featureVersion, Clock.systemUTC());
        }

        FeatureSnapshotProcessFunction(int configuredLookback, String featureVersion, Clock clock) {
            TechnicalFeatureSnapshotFactory.featureVersion(featureVersion, "1m", configuredLookback);
            this.configuredLookback = configuredLookback;
            this.featureVersion = featureVersion;
            this.clock = Objects.requireNonNull(clock);
        }

        @Override
        public void open(OpenContext context) {
            MapStateDescriptor<Long, KlineData> descriptor = new MapStateDescriptor<>(
                    "canonical-feature-window", Types.LONG, TypeInformation.of(KlineData.class));
            descriptor.enableTimeToLive(StateTtlConfig.newBuilder(Duration.ofDays(7))
                    .setUpdateType(StateTtlConfig.UpdateType.OnCreateAndWrite)
                    .setStateVisibility(StateTtlConfig.StateVisibility.NeverReturnExpired)
                    .cleanupInRocksdbCompactFilter(1000).build());
            window = getRuntimeContext().getMapState(descriptor);
            outcomes = new EnumMap<>(TechnicalFeatureSnapshotFactory.Outcome.class);
            for (var outcome : TechnicalFeatureSnapshotFactory.Outcome.values()) {
                outcomes.put(outcome, getRuntimeContext().getMetricGroup()
                        .addGroup("outcome", outcome.name()).counter("feature_snapshot_build_total"));
            }
            outsideWindow = getRuntimeContext().getMetricGroup().counter("feature_snapshot_outside_window_total");
        }

        @Override
        public void processElement(KlineData candidate, Context context, Collector<FeatureSnapshot> output) throws Exception {
            KlineData bar = CanonicalKlineContract.normalizeMeasurements(candidate);
            long key = DateTimeUtil.utcDateTimeToTimestamp(bar.getOpenTime());
            if (!CanonicalKlineContract.replaces(window.get(key), bar)) return;
            window.put(key, bar);
            TreeMap<Long, KlineData> ordered = new TreeMap<>();
            for (var entry : window.entries()) ordered.put(entry.getKey(), entry.getValue());
            int maximum = TechnicalFeatureSnapshotFactory.lookbackBars(bar.getInterval(), configuredLookback);
            while (ordered.size() > maximum) {
                Long oldest = ordered.firstKey();
                ordered.remove(oldest);
                window.remove(oldest);
            }
            if (!ordered.containsKey(key)) {
                outsideWindow.inc();
                return;
            }
            var result = TechnicalFeatureSnapshotFactory.build(new ArrayList<>(ordered.values()),
                    bar.getInterval(), configuredLookback, featureVersion, LocalDateTime.now(clock));
            outcomes.get(result.outcome()).inc();
            result.snapshot().ifPresent(snapshot -> output.collect(FeatureSnapshot.from(snapshot)));
        }
    }
}
