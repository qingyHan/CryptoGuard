package com.crypto.api.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ConsumerGroupListing;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * 按消费组计算 Kafka 积压（N-12）。
 *
 * <p>此前 {@code consumerLag} 读取的 Redis 键 {@code monitor:kafka:consumer_lag} 没有任何写入方，
 * 接口恒报「积压 0」。这里以 broker 上各分区的最新位移减去消费组已提交位移计算：Flink 作业在
 * checkpoint 完成时提交位移，因此积压包含最多一个 checkpoint 周期内已处理但未提交的消息。
 * 读取失败时返回 {@code UNAVAILABLE} 与 null，而不是 0。</p>
 */
@Slf4j
@Service
public class KafkaConsumerLagService {

    static final long CACHE_TTL_MS = 15_000L;
    private static final long ADMIN_TIMEOUT_MS = 3_000L;

    /** 读取消费组与位移的最小接口，便于在不连接 broker 的情况下测试计算逻辑。 */
    interface OffsetsReader {
        Set<String> groups() throws Exception;

        Map<TopicPartition, Long> committed(String group) throws Exception;

        Map<TopicPartition, Long> latest(Set<TopicPartition> partitions) throws Exception;
    }

    public record LagSnapshot(String status, Long totalLag, Map<String, Long> byGroup, long observedAt) {
    }

    private final OffsetsReader reader;
    private final LongSupplier clock;
    private final AtomicReference<LagSnapshot> cache = new AtomicReference<>();
    private final Admin admin;

    @Autowired
    public KafkaConsumerLagService(KafkaProperties kafkaProperties) {
        Admin created = Admin.create(kafkaProperties.buildAdminProperties(null));
        this.admin = created;
        this.reader = new AdminOffsetsReader(created);
        this.clock = System::currentTimeMillis;
    }

    KafkaConsumerLagService(OffsetsReader reader, LongSupplier clock) {
        this.admin = null;
        this.reader = reader;
        this.clock = clock;
    }

    public LagSnapshot current() {
        long now = clock.getAsLong();
        LagSnapshot cached = cache.get();
        if (cached != null && now - cached.observedAt() < CACHE_TTL_MS) {
            return cached;
        }
        LagSnapshot fresh = compute(now);
        cache.set(fresh);
        return fresh;
    }

    private LagSnapshot compute(long now) {
        try {
            Map<String, Map<TopicPartition, Long>> committedByGroup = new TreeMap<>();
            Set<TopicPartition> partitions = new HashSet<>();
            for (String group : reader.groups()) {
                Map<TopicPartition, Long> committed = reader.committed(group);
                committedByGroup.put(group, committed);
                partitions.addAll(committed.keySet());
            }
            Map<TopicPartition, Long> latest = partitions.isEmpty() ? Map.of() : reader.latest(partitions);
            Map<String, Long> byGroup = new LinkedHashMap<>();
            long total = 0L;
            for (Map.Entry<String, Map<TopicPartition, Long>> entry : committedByGroup.entrySet()) {
                long groupLag = 0L;
                for (Map.Entry<TopicPartition, Long> offset : entry.getValue().entrySet()) {
                    Long end = latest.get(offset.getKey());
                    if (end == null) {
                        throw new IllegalStateException("latest offset missing for " + offset.getKey());
                    }
                    groupLag += Math.max(0L, end - offset.getValue());
                }
                byGroup.put(entry.getKey(), groupLag);
                total += groupLag;
            }
            return new LagSnapshot("OBSERVED", total, byGroup, now);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unavailable(now, e);
        } catch (Exception e) {
            return unavailable(now, e);
        }
    }

    private static LagSnapshot unavailable(long now, Exception e) {
        log.warn("Kafka consumer lag unavailable: errorType={} message={}", e.getClass().getSimpleName(), e.getMessage());
        return new LagSnapshot("UNAVAILABLE", null, Map.of(), now);
    }

    @PreDestroy
    void close() {
        if (admin != null) {
            admin.close(java.time.Duration.ofSeconds(2));
        }
    }

    private record AdminOffsetsReader(Admin admin) implements OffsetsReader {

        @Override
        public Set<String> groups() throws Exception {
            Set<String> ids = new HashSet<>();
            for (ConsumerGroupListing listing : admin.listConsumerGroups().all()
                    .get(ADMIN_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                ids.add(listing.groupId());
            }
            return ids;
        }

        @Override
        public Map<TopicPartition, Long> committed(String group) throws Exception {
            Map<TopicPartition, OffsetAndMetadata> offsets = admin.listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata().get(ADMIN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            Map<TopicPartition, Long> result = new HashMap<>();
            offsets.forEach((tp, meta) -> {
                if (meta != null) {
                    result.put(tp, meta.offset());
                }
            });
            return result;
        }

        @Override
        public Map<TopicPartition, Long> latest(Set<TopicPartition> partitions) throws Exception {
            Map<TopicPartition, OffsetSpec> request = new HashMap<>();
            partitions.forEach(tp -> request.put(tp, OffsetSpec.latest()));
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> infos = admin.listOffsets(request).all()
                    .get(ADMIN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            Map<TopicPartition, Long> result = new HashMap<>();
            infos.forEach((tp, info) -> result.put(tp, info.offset()));
            return result;
        }
    }
}
