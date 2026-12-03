package com.crypto.collector.tool;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.utils.JsonUtil;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeader;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 人工触发的交易 DLQ 批量重放工具。
 * <p>
 * 只允许将合法信封重新发布到原始交易主题；每条消息在 broker 确认后才提交 DLQ offset。
 * 下游 DWD 以交易业务键去重，因此重启造成的 at-least-once 重放不会重复进入主事实流。
 * </p>
 * <pre>
 * java ...DlqReplayJob --bootstrap.servers kafka:29092 --group.id dlq-replay-ops \
 *   --max.records 100
 * </pre>
 */
public final class DlqReplayJob {

    private static final int DEFAULT_MAX_RECORDS = 100;
    private static final int MAX_RECORDS_LIMIT = 10_000;
    private static final int MAX_IDLE_POLLS = 3;
    private static final Duration ASSIGNMENT_TIMEOUT = Duration.ofSeconds(30);

    private DlqReplayJob() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseOptions(args);
        String bootstrap = required(options, "bootstrap.servers");
        String groupId = required(options, "group.id");
        int maxRecords = boundedInt(options.get("max.records"), DEFAULT_MAX_RECORDS, 1, MAX_RECORDS_LIMIT);
        String dlqTopic = options.getOrDefault("dlq.topic", KafkaTopics.CRYPTO_TRADES_DLQ);
        String targetTopic = options.getOrDefault("target.topic", KafkaTopics.CRYPTO_TRADES);
        if (targetTopic.isBlank() || targetTopic.equals(dlqTopic)) {
            throw new IllegalArgumentException("target.topic must be nonblank and different from dlq.topic");
        }

        Properties consumerProperties = new Properties();
        consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        consumerProperties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                "org.apache.kafka.common.serialization.StringDeserializer");
        consumerProperties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                "org.apache.kafka.common.serialization.StringDeserializer");
        consumerProperties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerProperties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, maxRecords);
        consumerProperties.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");

        Properties producerProperties = new Properties();
        producerProperties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        producerProperties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,
                "org.apache.kafka.common.serialization.StringSerializer");
        producerProperties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
                "org.apache.kafka.common.serialization.StringSerializer");
        producerProperties.put(ProducerConfig.ACKS_CONFIG, "all");
        producerProperties.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");

        int replayed;
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties);
             KafkaProducer<String, String> producer = new KafkaProducer<>(producerProperties)) {
            replayed = replay(consumer, producer, dlqTopic, targetTopic, maxRecords, ASSIGNMENT_TIMEOUT);
        }
        System.out.println("DLQ replay completed: records=" + replayed + ", target=" + targetTopic);
    }

    static int replay(Consumer<String, String> consumer, Producer<String, String> producer,
                      String dlqTopic, String targetTopic, int maxRecords, Duration assignmentTimeout) throws Exception {
        int replayed = 0;
        int idlePolls = 0;
        consumer.subscribe(List.of(dlqTopic));
        long assignmentDeadline = System.nanoTime() + assignmentTimeout.toNanos();
        while (replayed < maxRecords && idlePolls < MAX_IDLE_POLLS) {
            var assignedBefore = Set.copyOf(consumer.assignment());
            if (assignedBefore.isEmpty() && System.nanoTime() - assignmentDeadline >= 0) {
                throw new IllegalStateException("Timed out waiting for DLQ partition assignment on " + dlqTopic
                        + " after " + assignmentTimeout.toSeconds() + " seconds");
            }
            var records = consumer.poll(Duration.ofSeconds(1));
            var assignedAfter = consumer.assignment();
            if (!assignedBefore.isEmpty() || !assignedAfter.isEmpty()) {
                assignmentDeadline = System.nanoTime() + assignmentTimeout.toNanos();
            }
            if (records.isEmpty()) {
                // Group joins and rebalances do not prove that the assigned partitions are idle.
                idlePolls = !assignedBefore.isEmpty() && assignedBefore.equals(assignedAfter) ? idlePolls + 1 : 0;
                continue;
            }
            idlePolls = 0;
            Map<TopicPartition, OffsetAndMetadata> offsets = new HashMap<>();
            for (ConsumerRecord<String, String> record : records) {
                TradeDlqEnvelope envelope = parseAndValidate(record.value(), targetTopic);
                String replayId = UUID.randomUUID().toString();
                ProducerRecord<String, String> output = new ProducerRecord<>(
                        targetTopic, envelope.getOriginalKey(), envelope.getPayload());
                output.headers().add(new RecordHeader("x-replay-id", replayId.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                output.headers().add(new RecordHeader("x-original-dlq-offset",
                        (record.topic() + ":" + record.partition() + ":" + record.offset()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                if (envelope.getEventId() != null) {
                    output.headers().add(new RecordHeader("x-event-id", envelope.getEventId().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
                producer.send(output).get(30, TimeUnit.SECONDS);
                offsets.put(new TopicPartition(record.topic(), record.partition()), new OffsetAndMetadata(record.offset() + 1));
                replayed++;
                if (replayed >= maxRecords) {
                    break;
                }
            }
            producer.flush();
            consumer.commitSync(offsets);
        }
        return replayed;
    }

    static TradeDlqEnvelope parseAndValidate(String payload, String targetTopic) {
        TradeDlqEnvelope envelope = JsonUtil.fromJsonOrThrow(payload, TradeDlqEnvelope.class);
        if (!envelope.isReplayable(targetTopic)) {
            throw new IllegalArgumentException("invalid or unsupported DLQ envelope");
        }
        return envelope;
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--") || i + 1 >= args.length || args[i + 1].startsWith("--")) {
                throw new IllegalArgumentException("options must use --name value");
            }
            options.put(arg.substring(2), args[++i]);
        }
        return options;
    }

    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing --" + name);
        }
        return value;
    }

    private static int boundedInt(String value, int fallback, int min, int max) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(value)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid integer option: " + value, e);
        }
    }
}
