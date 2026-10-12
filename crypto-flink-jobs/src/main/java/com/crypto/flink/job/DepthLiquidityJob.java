package com.crypto.flink.job;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.function.DepthLiquidityAggregateFunction;
import com.crypto.flink.function.DepthLiquidityAlertFunction;
import com.crypto.flink.function.DepthLiquidityChangeFunction;
import com.crypto.flink.function.DepthLiquidityWindowFunction;
import com.crypto.flink.model.DepthLiquidityMetrics;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.sink.DepthLiquidityClickHouseSink;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.KafkaTopicMonitorRedisSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.util.ParameterTool;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;

/**
 * 盘口流动性纵深作业：深度快照 → 一分钟指标 → ClickHouse + 越限告警。
 *
 * <p>该作业由统一 depth 特性开关控制，默认不进入 steady-state；它不重建增量订单簿，
 * 仅分析采集端提供的 top-N 完整快照。</p>
 */
@Slf4j
public class DepthLiquidityJob {

    public static final String JOB_NAME = "Depth Liquidity Job";

    public static void main(String[] args) throws Exception {
        ParameterTool params = ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String sourceTopic = FlinkJobParameterUtils.resolveString(
                params, "depth.source.topic", "depth.source.topic", "DEPTH_SOURCE_TOPIC", KafkaTopics.CRYPTO_DEPTH);
        String clickhouseUrl = params.get(
                "clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC");
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);
        String redisHost = params.get("redis.host", "redis");
        int redisPort = params.getInt("redis.port", 6379);

        BigDecimal bandRatio = decimal(params, "depth.band.ratio", "0.01");
        DepthLiquidityAlertFunction alertFunction = DepthLiquidityAlertFunction.create(
                decimal(params, "alert.imbalance.warning", "0.65"),
                decimal(params, "alert.imbalance.critical", "0.85"),
                decimal(params, "alert.spread.warning", "0.003"),
                decimal(params, "alert.spread.critical", "0.01"),
                decimal(params, "alert.depth-drop.warning", "0.50"),
                decimal(params, "alert.depth-drop.critical", "0.75"),
                params.getLong("alert.min.samples", 10L));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        KafkaSource<DecodedKafkaRecord<DepthEvent>> source =
                KafkaSource.<DecodedKafkaRecord<DepthEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(sourceTopic)
                .setGroupId(params.get("kafka.group.id", "flink-depth-liquidity"))
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(
                        params.get("kafka.starting.offsets", "latest")))
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(
                        DepthEvent.class, "v1.depth-event"))
                .build();

        DataStream<DepthEvent> depthStream = KafkaDecodedSource.read(env,
                        source,
                        WatermarkStrategy.<DepthEvent>forBoundedOutOfOrderness(
                                        Duration.ofSeconds(3))
                                .withTimestampAssigner((event, timestamp) -> event.getEventTime() == null
                                                ? 0L : event.getEventTime())
                                .withIdleness(Duration.ofSeconds(30)),
                        "Kafka Depth Source", kafkaServers, "depth-malformed", DepthEvent.class)
                .filter(Objects::nonNull)
                .filter(DepthEvent::isValid)
                .name("有效盘口快照过滤")
                .uid("depth-valid-filter");

        DataStream<DepthLiquidityMetrics> metricsStream = depthStream
                .keyBy(DepthLiquidityJob::metricKey)
                .window(TumblingEventTimeWindows.of(Duration.ofMinutes(1)))
                .aggregate(
                        DepthLiquidityAggregateFunction.create(bandRatio),
                        new DepthLiquidityWindowFunction())
                .returns(TypeInformation.of(DepthLiquidityMetrics.class))
                .name("一分钟盘口流动性聚合")
                .uid("depth-liquidity-1m-aggregate")
                .keyBy(DepthLiquidityJob::metricsKey)
                .process(new DepthLiquidityChangeFunction())
                .returns(TypeInformation.of(DepthLiquidityMetrics.class))
                .name("盘口深度环比计算")
                .uid("depth-liquidity-change");

        metricsStream
                .sinkTo(new DepthLiquidityClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("盘口流动性 ClickHouse Sink")
                .uid("depth-liquidity-clickhouse-sink");

        DataStream<AlertRecord> alerts = metricsStream
                .flatMap(alertFunction)
                .returns(TypeInformation.of(AlertRecord.class))
                .name("盘口流动性告警判定")
                .uid("depth-liquidity-alert-evaluation");

        KafkaSink<String> alertSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<String>builder().setBootstrapServers(kafkaServers),
                        "depth-liquidity-alerts")
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_ALERTS)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();

        alerts.map(JsonUtil::toJson)
                .returns(Types.STRING)
                .sinkTo(alertSink)
                .name("盘口告警 Kafka Sink")
                .uid("depth-liquidity-alert-kafka-sink");
        alerts.sinkTo(new KafkaTopicMonitorRedisSink<>(
                        KafkaTopics.CRYPTO_ALERTS, "DepthLiquidityJob", redisHost, redisPort))
                .name("盘口告警 Topic Monitor")
                .uid("depth-liquidity-alert-monitor");

        log.info("启动盘口流动性作业: sourceTopic={}, bandRatio={}", sourceTopic, bandRatio);
        env.execute(JOB_NAME);
    }

    private static BigDecimal decimal(ParameterTool params, String key, String defaultValue) {
        try {
            return new BigDecimal(params.get(key, defaultValue));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("参数 " + key + " 不是合法小数", ex);
        }
    }

    private static String metricKey(DepthEvent event) {
        return safe(event.getExchange()) + ':' + safe(event.getSymbol());
    }

    private static String metricsKey(DepthLiquidityMetrics metrics) {
        return safe(metrics.getExchange()) + ':' + safe(metrics.getStdSymbol());
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
