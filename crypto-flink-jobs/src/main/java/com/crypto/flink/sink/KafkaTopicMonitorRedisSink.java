package com.crypto.flink.sink;

import com.crypto.common.monitoring.KafkaTopicObservation;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Kafka 生产侧观测。该旁路记录 Flink 输出流活动，Kafka 事务提交由独立的业务 sink 负责。
 */
@Slf4j
public class KafkaTopicMonitorRedisSink<T> implements Sink<T> {

    private static final long serialVersionUID = 1L;

    private final String topic;
    private final String producerName;
    private final String redisHost;
    private final int redisPort;

    public KafkaTopicMonitorRedisSink(String topic, String producerName, String redisHost, int redisPort) {
        this.topic = topic;
        this.producerName = producerName;
        this.redisHost = redisHost;
        this.redisPort = redisPort;
    }

    @Override
    public SinkWriter<T> createWriter(WriterInitContext context) {
        return new TopicMonitorWriter<>(topic, producerName, redisHost, redisPort);
    }

    private static class TopicMonitorWriter<T> implements SinkWriter<T> {
        private static final int POOL_MAX_TOTAL = 16;
        private static final int POOL_MAX_IDLE = 8;
        private static final int POOL_MIN_IDLE = 1;
        private static final long POOL_MAX_WAIT_MS = 3_000L;
        private static final int JEDIS_CONNECT_TIMEOUT_MS = 5_000;
        private static final int UPDATE_BATCH_SIZE = 100;
        private static final long UPDATE_INTERVAL_MS = 5_000L;

        private final String topic;
        private final String producerName;
        private final JedisPool jedisPool;
        private final String observationKey;
        private long pendingProduced = 0L;
        private long latestObservationAt;
        private long lastFlushAt;

        private TopicMonitorWriter(String topic, String producerName, String redisHost, int redisPort) {
            this.topic = topic;
            this.producerName = producerName;
            this.observationKey = KafkaTopicObservation.key(topic);
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(POOL_MAX_TOTAL);
            poolConfig.setMaxIdle(POOL_MAX_IDLE);
            poolConfig.setMinIdle(POOL_MIN_IDLE);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setTestWhileIdle(true);
            poolConfig.setMaxWait(Duration.ofMillis(POOL_MAX_WAIT_MS));
            this.jedisPool = RedisPoolFactory.create(poolConfig, redisHost, redisPort, JEDIS_CONNECT_TIMEOUT_MS);
            this.lastFlushAt = System.currentTimeMillis();
        }

        @Override
        public void write(T element, Context context) {
            long now = System.currentTimeMillis();
            pendingProduced++;
            latestObservationAt = Math.max(latestObservationAt, now);
            if (pendingProduced >= UPDATE_BATCH_SIZE || now - lastFlushAt >= UPDATE_INTERVAL_MS) {
                flushMonitoring(now);
            }
        }

        @Override
        public void flush(boolean endOfInput) {
            flushMonitoring(System.currentTimeMillis());
        }

        @Override
        public void close() {
            flushMonitoring(System.currentTimeMillis());
            try {
                jedisPool.close();
            } catch (Exception e) {
                log.debug("Closing KafkaTopicMonitorRedisSink pool failed: topic={}, err={}", topic, e.getMessage());
            }
        }

        private void flushMonitoring(long now) {
            if (pendingProduced <= 0) {
                return;
            }

            try (Jedis jedis = jedisPool.getResource()) {
                jedis.eval(KafkaTopicObservation.UPDATE_SCRIPT, List.of(observationKey), List.of(
                        Long.toString(pendingProduced), Long.toString(latestObservationAt), producerName,
                        UUID.randomUUID().toString()));
            } catch (Exception e) {
                log.warn("Kafka topic monitor flush failed: topic={}, producer={}, pending={}, err={}",
                        topic, producerName, pendingProduced, e.getMessage());
            } finally {
                // A lost Redis response can follow a successful increment. Discard instead of double counting.
                lastFlushAt = now;
                pendingProduced = 0L;
                latestObservationAt = 0L;
            }
        }
    }
}
