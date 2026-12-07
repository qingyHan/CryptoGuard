package com.crypto.collector.tool;

import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.utils.JsonUtil;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DlqReplayJobTest {

    @Test
    void rejectsMalformedEnvelope() {
        assertThrows(IllegalArgumentException.class,
                () -> DlqReplayJob.parseAndValidate("{}", "crypto-trades"));
    }

    @Test
    void validatesCanonicalEnvelope() {
        TradeDlqEnvelope envelope = TradeDlqEnvelope.builder()
                .schemaVersion(TradeDlqEnvelope.SCHEMA_ID)
                .originalTopic("crypto-trades")
                .originalKey("BTC-USDT")
                .payload("{\"id\":\"event-1\"}")
                .replayAttempts(0)
                .build();
        TradeDlqEnvelope parsed = DlqReplayJob.parseAndValidate(JsonUtil.toJson(envelope), "crypto-trades");
        assertEquals("BTC-USDT", parsed.getOriginalKey());
        envelope.setOriginalTopic("crypto-trades-stage");
        String custom = JsonUtil.toJson(envelope);
        assertEquals("crypto-trades-stage", DlqReplayJob.parseAndValidate(custom, "crypto-trades-stage").getOriginalTopic());
        assertThrows(IllegalArgumentException.class,
                () -> DlqReplayJob.parseAndValidate(custom, "crypto-trades"));
    }

    @Test
    void rejectsReplayBackIntoItsOwnDeadLetterTopicBeforeConnecting() {
        assertThrows(IllegalArgumentException.class, () -> DlqReplayJob.main(new String[] {
                "--bootstrap.servers", "127.0.0.1:1", "--group.id", "synthetic-test",
                "--dlq.topic", "custom-dlq", "--target.topic", "custom-dlq" }));
    }

    @Test
    void waitsForGroupAssignmentBeforeCountingEmptyPolls() throws Exception {
        var partition = new TopicPartition("synthetic-dlq", 0);
        var envelope = TradeDlqEnvelope.builder().schemaVersion(TradeDlqEnvelope.SCHEMA_ID)
                .originalTopic("synthetic-raw").originalKey("synthetic-key").payload("{\"id\":\"event-1\"}").build();
        try (var consumer = new MockConsumer<String, String>(OffsetResetStrategy.EARLIEST);
             var producer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer())) {
            consumer.updateBeginningOffsets(Map.of(partition, 0L));
            consumer.scheduleNopPollTask();
            consumer.scheduleNopPollTask();
            consumer.scheduleNopPollTask();
            consumer.schedulePollTask(() -> consumer.rebalance(List.of(partition)));
            consumer.schedulePollTask(() -> consumer.addRecord(new ConsumerRecord<>(
                    partition.topic(), partition.partition(), 0L, "synthetic-key", JsonUtil.toJson(envelope))));

            assertEquals(1, DlqReplayJob.replay(consumer, producer, partition.topic(), "synthetic-raw", 1,
                    Duration.ofSeconds(30)));
            assertEquals(1, producer.history().size());
            assertEquals(envelope.getPayload(), producer.history().getFirst().value());
            assertEquals(1L, consumer.committed(Set.of(partition)).get(partition).offset());
        }
    }

    @Test
    void failsExplicitlyWhenGroupAssignmentTimesOut() {
        try (var consumer = new MockConsumer<String, String>(OffsetResetStrategy.EARLIEST);
             var producer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer())) {
            var failure = assertThrows(IllegalStateException.class,
                    () -> DlqReplayJob.replay(consumer, producer, "synthetic-dlq", "synthetic-raw", 1, Duration.ZERO));
            assertTrue(failure.getMessage().contains("DLQ partition assignment on synthetic-dlq"));
            assertTrue(producer.history().isEmpty());
        }
    }
}
