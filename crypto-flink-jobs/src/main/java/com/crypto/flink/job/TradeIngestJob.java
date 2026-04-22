package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.FlinkJobParameterUtils;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import com.crypto.flink.sink.TradeClickHouseSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.util.ParameterTool;
import org.apache.flink.connector.kafka.source.KafkaSource;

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

        KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(tradeSourceTopic)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                .build();

        log.info("TradeIngestJob starting: sourceTopic={}", tradeSourceTopic);

        DataStream<TradeEvent> tradeStream = env.fromSource(
                source,
                WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, timestamp) -> event.getEventTime() == null ? 0L : event.getEventTime())
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Trade Source");

        tradeStream.filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                .sinkTo(new TradeClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("Trade ClickHouse Sink");

        env.execute("Trade Ingest Job");
    }

}
