package com.crypto.api.service;

import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KafkaConsumerLagServiceTest {

    private static final TopicPartition T0 = new TopicPartition("crypto-trades", 0);
    private static final TopicPartition T1 = new TopicPartition("crypto-trades", 1);
    private static final TopicPartition D0 = new TopicPartition("crypto-trades-dwd", 0);

    private static KafkaConsumerLagService.OffsetsReader reader(AtomicInteger calls) {
        return new KafkaConsumerLagService.OffsetsReader() {
            @Override
            public Set<String> groups() {
                calls.incrementAndGet();
                return Set.of("flink-dwd-etl", "flink-kline-aggregation");
            }

            @Override
            public Map<TopicPartition, Long> committed(String group) {
                return group.equals("flink-dwd-etl") ? Map.of(T0, 90L, T1, 200L) : Map.of(D0, 40L);
            }

            @Override
            public Map<TopicPartition, Long> latest(Set<TopicPartition> partitions) {
                return Map.of(T0, 100L, T1, 200L, D0, 75L);
            }
        };
    }

    @Test
    void springCanConstructTheServiceFromKafkaProperties() {
        // 两个构造器时 Spring 需要明确的注入构造器；单测直接 new 发现不了（真实栈启动失败过）
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(org.springframework.boot.autoconfigure.kafka.KafkaProperties.class)
                .withBean(KafkaConsumerLagService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(KafkaConsumerLagService.class);
                });
    }

    @Test
    void lagIsLatestMinusCommittedPerGroup() {
        KafkaConsumerLagService service = new KafkaConsumerLagService(reader(new AtomicInteger()), () -> 1_000L);

        KafkaConsumerLagService.LagSnapshot snapshot = service.current();

        assertThat(snapshot.status()).isEqualTo("OBSERVED");
        assertThat(snapshot.byGroup()).containsEntry("flink-dwd-etl", 10L).containsEntry("flink-kline-aggregation", 35L);
        assertThat(snapshot.totalLag()).isEqualTo(45L);
    }

    @Test
    void groupsWithoutOffsetsReportNoEvidence() throws Exception {
        KafkaConsumerLagService.OffsetsReader offsets = mock();
        when(offsets.groups()).thenReturn(Set.of("starting"));
        when(offsets.committed("starting")).thenReturn(Map.of());

        assertThat(new KafkaConsumerLagService(offsets, () -> 1_000L).current())
                .isEqualTo(new KafkaConsumerLagService.LagSnapshot("NO_OFFSETS", null, Map.of(), 1_000L));
    }

    @ParameterizedTest
    @CsvSource({"10, OBSERVED", "9, UNAVAILABLE"})
    void reportsZeroOnlyWhenKnownOffsetsMatch(long latest, String status) throws Exception {
        KafkaConsumerLagService.OffsetsReader offsets = mock();
        when(offsets.groups()).thenReturn(Set.of("flink", "starting"));
        when(offsets.committed("flink")).thenReturn(Map.of(T0, 10L));
        when(offsets.committed("starting")).thenReturn(Map.of());
        when(offsets.latest(Set.of(T0))).thenReturn(Map.of(T0, latest));

        var snapshot = new KafkaConsumerLagService(offsets, () -> 1_000L).current();

        assertThat(snapshot.status()).isEqualTo(status);
        if (latest == 10L) {
            assertThat(snapshot.totalLag()).isZero();
            assertThat(snapshot.byGroup()).containsExactlyEntriesOf(Map.of("flink", 0L));
        } else {
            assertThat(snapshot.totalLag()).isNull();
        }
    }

    @Test
    void unreadableBrokerIsUnavailableNotZero() {
        KafkaConsumerLagService service = new KafkaConsumerLagService(new KafkaConsumerLagService.OffsetsReader() {
            @Override
            public Set<String> groups() throws Exception {
                throw new java.util.concurrent.TimeoutException("broker down");
            }

            @Override
            public Map<TopicPartition, Long> committed(String group) {
                return Map.of();
            }

            @Override
            public Map<TopicPartition, Long> latest(Set<TopicPartition> partitions) {
                return Map.of();
            }
        }, () -> 1_000L);

        KafkaConsumerLagService.LagSnapshot snapshot = service.current();

        assertThat(snapshot.status()).isEqualTo("UNAVAILABLE");
        assertThat(snapshot.totalLag()).isNull();
    }

    @Test
    void resultIsCachedForFifteenSeconds() {
        AtomicInteger calls = new AtomicInteger();
        AtomicLong now = new AtomicLong(1_000L);
        KafkaConsumerLagService service = new KafkaConsumerLagService(reader(calls), now::get);

        service.current();
        now.set(1_000L + KafkaConsumerLagService.CACHE_TTL_MS - 1);
        service.current();
        assertThat(calls).hasValue(1);
        now.set(1_000L + KafkaConsumerLagService.CACHE_TTL_MS);
        service.current();
        assertThat(calls).hasValue(2);
    }
}
