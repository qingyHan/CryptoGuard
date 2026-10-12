package com.crypto.collector.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.DepthEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 盘口深度事件处理器：每条 {@link DepthEvent} 快照
 * <ol>
 * <li>写 Redis 最新快照 {@code market:depth:<exchange>:<symbol>}（JSON 字符串，短 TTL，供 API 即时读）；</li>
 * <li>发布到 Kafka {@code crypto-depth}（供后续 Flink 流动性指标/ClickHouse 持久化）。</li>
 * </ol>
 *
 * <p>快照用 {@link StringRedisTemplate} + JSON 字符串落地，<b>刻意与 collector/API 各自的
 * GenericJackson RedisTemplate 解耦</b>，避免两侧序列化器配置漂移导致的运行期静默反序列化失败。</p>
 *
 * <p>写入路径受 leadership gate 约束：非 leader 实例不写 Redis/Kafka，避免 split-brain 双写。</p>
 *
 */
@Slf4j
@Component
public class DepthEventProcessor {

    private final StringRedisTemplate stringRedisTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final boolean publishToKafka;
    private final long snapshotTtlSeconds;

    private final AtomicLong processedCount = new AtomicLong(0);
    private final AtomicLong redisFailureCount = new AtomicLong(0);
    private final AtomicLong kafkaFailureCount = new AtomicLong(0);

    /** leadership fencing：默认始终是 leader（单实例场景），由 DataCollectorService 注入真实供给。 */
    private volatile Supplier<Boolean> leadershipActiveSupplier = () -> Boolean.TRUE;

    /** depth 采集出口事件时间滞后直方图（可选注入）。 */
    private volatile DistributionSummary lagSummary;

    public DepthEventProcessor(
            StringRedisTemplate stringRedisTemplate,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            @Value("${crypto.collector.depth.publish-kafka:true}") boolean publishToKafka,
            @Value("${crypto.collector.depth.snapshot-ttl-seconds:30}") long snapshotTtlSeconds) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.publishToKafka = publishToKafka;
        this.snapshotTtlSeconds = Math.max(5, snapshotTtlSeconds);
    }

    @Autowired(required = false)
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        if (meterRegistry != null) {
            this.lagSummary = DistributionSummary
                    .builder("collector.depth.event.time.lag.ms")
                    .description("Depth egress lag: ingest time minus exchange event time (ms)")
                    .publishPercentileHistogram()
                    .maximumExpectedValue(60_000.0)
                    .register(meterRegistry);
        }
    }

    public void setLeadershipGate(Supplier<Boolean> activeSupplier) {
        if (activeSupplier != null) {
            this.leadershipActiveSupplier = activeSupplier;
        }
    }

    public void process(DepthEvent event) {
        if (event == null || !event.isValid()) {
            return;
        }
        if (!Boolean.TRUE.equals(leadershipActiveSupplier.get())) {
            return; // 非 leader：不写，避免双写
        }

        recordLag(event);

        String json;
        try {
            json = objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            log.warn("Depth serialize failed symbol={} err={}", event.getSymbol(), e.getMessage());
            return;
        }

        // 1. Redis 最新快照（短 TTL：陈旧自动过期，API 读不到即回落，不会用过期簿）
        try {
            String key = RedisKeys.buildDepthSnapshotKey(event.getExchange(), event.getSymbol());
            stringRedisTemplate.opsForValue().set(key, json, snapshotTtlSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            long n = redisFailureCount.incrementAndGet();
            if (n == 1 || n % 100 == 0) {
                log.warn("Depth Redis snapshot write failed symbol={} total={} err={}",
                        event.getSymbol(), n, e.getMessage());
            }
        }

        // 2. Kafka 发布（best-effort，失败不影响 Redis 快照可用）
        if (publishToKafka) {
            try {
                kafkaTemplate.send(KafkaTopics.CRYPTO_DEPTH, event.getSymbol(), json)
                        .whenComplete((r, ex) -> {
                            if (ex != null) {
                                long n = kafkaFailureCount.incrementAndGet();
                                if (n == 1 || n % 100 == 0) {
                                    log.warn("Depth Kafka publish failed symbol={} total={} err={}",
                                            event.getSymbol(), n, ex.getMessage());
                                }
                            }
                        });
            } catch (Exception e) {
                kafkaFailureCount.incrementAndGet();
            }
        }

        processedCount.incrementAndGet();
    }

    private void recordLag(DepthEvent event) {
        DistributionSummary summary = lagSummary;
        if (summary != null && "EXCHANGE".equals(event.getEventTimeSource())
                && event.getEventTime() != null && event.getIngestTime() != null) {
            long lag = event.getIngestTime() - event.getEventTime();
            if (lag >= 0) {
                summary.record(lag);
            }
        }
    }

    public long getProcessedCount() {
        return processedCount.get();
    }

    public long getRedisFailureCount() {
        return redisFailureCount.get();
    }

    public long getKafkaFailureCount() {
        return kafkaFailureCount.get();
    }
}
