package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.analytics.EnhancedAlertEngine;
import com.crypto.flink.analytics.EnhancedAlertEngine.Alert;
import com.crypto.flink.analytics.RealTimeAnalyzer;
import com.crypto.flink.analytics.RealTimeAnalyzer.AnalysisResult;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.function.ArbitrageAnalysisFunction;
import com.crypto.flink.function.TradeToKlineAggregateFunction;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import com.crypto.flink.sink.ClickHouseSink;
import com.crypto.flink.sink.DwsKlineClickHouseSink;
import com.crypto.flink.sink.RedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.functions.RichMapFunction;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeHint;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * K线聚合与实时智能分析全能作业 (Flink 2.0 Production Ready)
 */
@Slf4j
public class KlineAggregationJob {

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String clickhouseUrl = params.get("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data");
        String clickhousePassword = params.get("clickhouse.password", "");
        String redisHost = params.get("redis.host", "redis");
        int redisPort = params.getInt("redis.port", 6379);
        String kafkaStartingOffsets = params.get("kafka.starting.offsets", "latest");
        boolean debugPrintEnabled = params.getBoolean("debug.print.enabled", false);

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 4));
        FlinkCheckpointUtils.configure(env, params);

        KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_TRADES)
                .setGroupId("flink-kline-aggregation-v5")
                .setStartingOffsets(resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                .build();

        DataStream<TradeEvent> rawTradeStream = env.fromSource(source, WatermarkStrategy
                .<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                .withTimestampAssigner((event, timestamp) -> event.getEventTime() != null ? event.getEventTime() : System.currentTimeMillis())
                .withIdleness(Duration.ofSeconds(30)), "Kafka Source");

        // 1. 实时套利分析与原始流标准化
        SingleOutputStreamOperator<TradeEvent> processedStream = rawTradeStream
                .filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                .keyBy(TradeEvent::getSymbol)
                .process(new ArbitrageAnalysisFunction())
                .uid("arbitrage-logic")
                .name("Arbitrage & Filtering");

        // 提取套利预警 (Side Output)
        DataStream<Alert> arbitrageAlerts = processedStream.getSideOutput(ArbitrageAnalysisFunction.ARBITRAGE_ALERTS);

        // 2. 基础 1m K线生成
        DataStream<KlineData> klineStream = processedStream
                .keyBy(TradeEvent::getSymbol)
                .window(TumblingEventTimeWindows.of(Duration.ofMinutes(1)))
                .allowedLateness(Duration.ofSeconds(30))
                .aggregate(new TradeToKlineAggregateFunction())
                .returns(TypeInformation.of(KlineData.class))
                .name("1m Aggregate");

        SingleOutputStreamOperator<KlineData> enrichedKlineStream = klineStream
                .map(kline -> {
                    kline.setInterval("1m");
                    kline.setInsertTime(DateTimeUtil.now());
                    return kline;
                })
                .returns(TypeInformation.of(KlineData.class));

        // 3. 实时技术指标分析 (ADS层核心)
        DataStream<AnalysisResult> analysisStream = enrichedKlineStream
                .keyBy(KlineData::getSymbol)
                .process(new KeyedProcessFunction<String, KlineData, AnalysisResult>() {
                    private transient ValueState<RealTimeAnalyzer> state;
                    @Override
                    public void open(OpenContext ctx) {
                        state = getRuntimeContext().getState(new ValueStateDescriptor<>("analyzer", RealTimeAnalyzer.class));
                    }
                    @Override
                    public void processElement(KlineData kline, Context ctx, Collector<AnalysisResult> out) throws Exception {
                        RealTimeAnalyzer analyzer = state.value();
                        if (analyzer == null) analyzer = new RealTimeAnalyzer(kline.getSymbol());
                        AnalysisResult result = analyzer.analyze(kline);
                        state.update(analyzer);
                        out.collect(result);
                    }
                })
                .returns(TypeInformation.of(AnalysisResult.class))
                .name("RSI/Trend Analysis");

        // 4. K线异常检测生成预警 (ADS层核心)
        DataStream<Alert> normalAlerts = analysisStream
                .map(new RichMapFunction<AnalysisResult, List<Alert>>() {
                    private transient EnhancedAlertEngine engine;
                    @Override
                    public void open(OpenContext ctx) { engine = new EnhancedAlertEngine(); }
                    @Override
                    public List<Alert> map(AnalysisResult analysis) { return engine.analyzeAndAlert(analysis); }
                })
                .returns(new TypeHint<List<Alert>>(){}.getTypeInfo())
                .flatMap((List<Alert> alerts, Collector<Alert> out) -> {
                    if (alerts != null) alerts.forEach(out::collect);
                })
                .returns(TypeInformation.of(Alert.class))
                .name("Normal Alert Gen");

        // 5. 预警合流与输出 (集成常规预警与套利预警)
        DataStream<Alert> totalAlertStream = normalAlerts.union(arbitrageAlerts);

        KafkaSink<String> alertSink = KafkaSink.<String>builder()
                .setBootstrapServers(kafkaServers)
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_ALERTS)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();

        totalAlertStream
                .map(JsonUtil::toJson)
                .returns(Types.STRING)
                .sinkTo(alertSink)
                .name("Alert Kafka Sink");

        // 6. 持久化 Sinks (ClickHouse & Redis)
        enrichedKlineStream.sinkTo(new ClickHouseSink(clickhouseUrl, clickhousePassword, redisHost, redisPort)).name("ODS Sink");
        enrichedKlineStream.sinkTo(new DwsKlineClickHouseSink(clickhouseUrl, clickhousePassword)).name("DWS 1m Sink");
        enrichedKlineStream.sinkTo(new RedisSink(redisHost, redisPort)).name("Redis Sink");

        // 7. 多周期聚合 (5m, 15m, 1h)
        for (TimeframeSpec tf : TimeframeSpec.EXTRA_TIMEFRAMES) {
            processedStream
                    .keyBy(TradeEvent::getSymbol)
                    .window(TumblingEventTimeWindows.of(tf.duration))
                    .aggregate(new TradeToKlineAggregateFunction())
                    .returns(TypeInformation.of(KlineData.class))
                    .map(kline -> {
                        kline.setInterval(tf.label);
                        kline.setInsertTime(DateTimeUtil.now());
                        return kline;
                    })
                    .returns(TypeInformation.of(KlineData.class))
                    .sinkTo(new DwsKlineClickHouseSink(clickhouseUrl, clickhousePassword, tf.dwsTable))
                    .name("DWS " + tf.label + " Sink");
        }

        if (debugPrintEnabled) {
            totalAlertStream.print("Total Alert");
        }

        env.execute("Kline Aggregation Job");
    }

    private static OffsetsInitializer resolveOffsetsInitializer(String mode) {
        return "earliest".equalsIgnoreCase(mode) ? OffsetsInitializer.earliest() : OffsetsInitializer.latest();
    }

    private enum TimeframeSpec {
        TF_5M (Duration.ofMinutes(5),  "5m",  "dws_kline_5m"),
        TF_15M(Duration.ofMinutes(15), "15m", "dws_kline_15m"),
        TF_1H (Duration.ofHours(1),    "1h",  "dws_kline_1h");
        static final TimeframeSpec[] EXTRA_TIMEFRAMES = values();
        final Duration duration;
        final String   label;
        final String   dwsTable;
        TimeframeSpec(Duration duration, String label, String dwsTable) {
            this.duration = duration;
            this.label = label;
            this.dwsTable = dwsTable;
        }
    }
}
