package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.sink.TradeClickHouseSink;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.util.ParameterTool;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.api.common.serialization.SimpleStringSchema;

import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;

import java.time.Duration;
import java.util.Objects;

/**
 * TradeEvent -> ClickHouse ODS
 */
@Slf4j
public class TradeIngestJob {

    public static void main(String[] args) throws Exception {
        final ParameterTool params = ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String tradeSourceTopic = FlinkJobParameterUtils.resolveString(
                params,
                "trade.source.topic",
                "trade.source.topic",
                "RAW_TRADE_TOPIC",
                KafkaTopics.CRYPTO_TRADES);
        String clickhouseUrl = params.get("clickhouse.url",
                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC"));
        String clickhousePassword = FlinkJobParameterUtils.resolveClickHousePassword(params);
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-trade-ingest"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 1));
        FlinkCheckpointUtils.configure(env, params);

        KafkaSource<DecodedKafkaRecord<TradeEvent>> source =
                KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(tradeSourceTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(
                        TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();

        log.info("TradeIngestJob starting: sourceTopic={}", tradeSourceTopic);

        DataStream<TradeEvent> tradeStream = KafkaDecodedSource.read(env,
                source,
                WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, timestamp) -> event.getEventTime() == null
                                        ? 0L : event.getEventTime())
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Trade Source", kafkaServers, "trade-ingest-malformed", TradeEvent.class);

        DataStream<TradeEvent> nonNullTrades = tradeStream.filter(Objects::nonNull);
        nonNullTrades.filter(event -> event.isValid() && TradeClickHouseSink.isPersistable(event))
                .sinkTo(new TradeClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("Trade ClickHouse Sink");

        // 保留格式错误或违反合同的输入，使其可观测、可重放，避免在 ODS 边界前静默丢弃。
        KafkaSink<String> invalidTradeSink = KafkaSinkUtils.withExactlyOnce(
                KafkaSink.<String>builder().setBootstrapServers(kafkaServers)
                        .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                                .setTopic(KafkaTopics.CRYPTO_TRADES_DLQ)
                                .setValueSerializationSchema(new SimpleStringSchema())
                                .build()),
                "trade-ingest-invalid").build();
        nonNullTrades.filter(event -> !event.isValid() || !TradeClickHouseSink.isPersistable(event))
                .map(event -> toDlqEnvelopeJson(event, tradeSourceTopic, System.currentTimeMillis()))
                .returns(String.class)
                .sinkTo(invalidTradeSink)
                .name("Trade Invalid Input DLQ");

        env.execute("Trade Ingest Job");
    }

    public static String toDlqEnvelopeJson(TradeEvent event, String sourceTopic, long failedAtEpochMs) {
        if (sourceTopic == null || sourceTopic.isBlank()) {
            throw new IllegalArgumentException("DLQ 来源 topic 不能为空");
        }
        String key = event != null && event.getSymbol() != null && !event.getSymbol().isBlank()
                ? event.getSymbol().trim()
                : "UNKNOWN";
        TradeDlqEnvelope envelope = TradeDlqEnvelope.builder()
                .schemaVersion(TradeDlqEnvelope.SCHEMA_ID)
                .originalTopic(sourceTopic)
                .originalKey(key)
                .eventId(TradeEvent.stableEventId(event))
                .payload(JsonUtil.toJson(event))
                .failureType("ODS_PERSISTABILITY_REJECTED")
                .failureMessage("TradeEvent rejected by TradeClickHouseSink.isPersistable")
                .failedAtEpochMs(failedAtEpochMs)
                .replayAttempts(0)
                .build();
        return JsonUtil.toJson(envelope);
    }

}
