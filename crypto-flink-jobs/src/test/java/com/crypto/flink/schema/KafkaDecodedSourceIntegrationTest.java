package com.crypto.flink.schema;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.config.CanonicalSourceBinding;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 使用独立 Docker Kafka 验证完整算子图、事务隔离输出和毒消息后的持续消费。 */
@EnabledIfSystemProperty(named = "test.kafka.bootstrap", matches = ".+")
class KafkaDecodedSourceIntegrationTest {
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    void malformedInputIsCommittedWhileFollowingEventsContinue() throws Exception {
        String broker = System.getProperty("test.kafka.bootstrap");
        String rawTopic = "quality-trades-" + UUID.randomUUID();
        try (AdminClient admin = AdminClient.create(Map.of("bootstrap.servers", broker))) {
            admin.createTopics(List.of(new NewTopic(rawTopic, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
            if (!admin.listTopics().names().get().contains(KafkaTopics.CRYPTO_INGEST_MALFORMED)) {
                admin.createTopics(List.of(new NewTopic(KafkaTopics.CRYPTO_INGEST_MALFORMED, 1, (short) 1)))
                        .all().get(15, TimeUnit.SECONDS);
            }
        }
        // 短于 Kafka 默认请求超时的配置也须可用，不能在客户端装配阶段被拒绝。
        var binding = CanonicalSourceBinding.inspect(broker, rawTopic, 5);
        assertEquals(1, binding.partitions());
        assertEquals(rawTopic, binding.topic());
        binding.requireSameSource(CanonicalSourceBinding.inspect(broker, rawTopic, 10));
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                "bootstrap.servers", broker, "key.serializer", StringSerializer.class,
                "value.serializer", StringSerializer.class))) {
            for (String json : List.of("{\"s\":\"BTC-USDT\",\"t\":1}", "{broken",
                    "{\"s\":\"BTC-USDT\",\"t\":2}")) {
                producer.send(new ProducerRecord<>(rawTopic, "BTC-USDT", json)).get(15, TimeUnit.SECONDS);
            }
        }

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(1);
        env.enableCheckpointing(100);
        KafkaSource<DecodedKafkaRecord<TradeEvent>> source = KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(broker).setTopics(rawTopic).setGroupId(rawTopic)
                .setStartingOffsets(OffsetsInitializer.earliest()).setBounded(OffsetsInitializer.latest())
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();
        List<Long> tradeIds = new ArrayList<>();
        try (var events = KafkaDecodedSource.read(env, source, WatermarkStrategy.noWatermarks(),
                "质量验证", broker, rawTopic, TradeEvent.class).executeAndCollect()) {
            while (events.hasNext()) {
                tradeIds.add(events.next().getTradeId());
            }
        }
        assertEquals(List.of(1L, 2L), tradeIds);

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, broker,
                ConsumerConfig.GROUP_ID_CONFIG, rawTopic + "-verify",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(KafkaTopics.CRYPTO_INGEST_MALFORMED));
            String evidence = null;
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (evidence == null && System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (record.value().contains(rawTopic)) {
                        evidence = record.value();
                    }
                }
            }
            assertNotNull(evidence, "事务提交后必须可读取失败证据");
            var failure = com.crypto.common.utils.JsonUtil.fromJsonOrThrow(evidence,
                    com.crypto.common.entity.KafkaDecodeFailure.class);
            assertEquals(1L, failure.getOffset());
            assertEquals(0, failure.getPartition());
            assertEquals("{broken", new String(java.util.Base64.getDecoder().decode(failure.getPayloadBase64()),
                    java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
