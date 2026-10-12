package com.crypto.flink.sink;

import com.crypto.common.constants.RedisKeys;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.Pipeline;

import java.io.IOException;
import java.time.Duration;

/**
 * Kafka topic 生产侧监控 Sink。
 *
 * <p>该 sink 不写业务数据，只把“某个作业正在向哪个 topic 产出消息”这一事实
 * 以低成本方式写入 Redis，供 API / runtime gate 做 topic-level 健康判断。</p>
 *
 * <p>设计原则：</p>
 * <ul>
 *   <li>最佳努力，不因 Redis 监控失败阻断主业务链路</li>
 *   <li>支持累计计数、最近消息时间、估算吞吐与 producer 标识</li>
 *   <li>适合挂在 Kafka producer 上游数据流末端作为 side sink</li>
 * </ul>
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
    public SinkWriter<T> createWriter(WriterInitContext context) throws IOException {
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
        private final String keyPrefix;
        private long totalProduced = 0L;
        private long pendingProduced = 0L;
        private long lastStatsUpdateTime;

        private TopicMonitorWriter(String topic, String producerName, String redisHost, int redisPort) {
            this.topic = topic;
            this.producerName = producerName;
            this.keyPrefix = RedisKeys.KAFKA_TOPIC_MONITOR_PREFIX + topic + ":";
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(POOL_MAX_TOTAL);
            poolConfig.setMaxIdle(POOL_MAX_IDLE);
            poolConfig.setMinIdle(POOL_MIN_IDLE);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setTestWhileIdle(true);
            poolConfig.setMaxWait(Duration.ofMillis(POOL_MAX_WAIT_MS));
            this.jedisPool = RedisPoolFactory.create(poolConfig, redisHost, redisPort, JEDIS_CONNECT_TIMEOUT_MS);
            this.lastStatsUpdateTime = System.currentTimeMillis();

            initTopicMonitorState();
        }

        @Override
        public void write(T element, Context context) {
            pendingProduced++;
            totalProduced++;

            long now = System.currentTimeMillis();
            if (pendingProduced >= UPDATE_BATCH_SIZE || (now - lastStatsUpdateTime) >= UPDATE_INTERVAL_MS) {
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

        private void initTopicMonitorState() {
            try (Jedis jedis = jedisPool.getResource()) {
                long now = System.currentTimeMillis();
                jedis.set(key("status"), "STARTING");
                jedis.set(key("producer"), producerName);
                jedis.set(key("messages_per_second"), "0.0");
                jedis.set(key("last_message_time"), String.valueOf(now));
                jedis.set(key("last_update_time"), String.valueOf(now));
            } catch (Exception e) {
                log.warn("Init Kafka topic monitor failed: topic={}, producer={}, err={}",
                        topic, producerName, e.getMessage());
            }
        }

        private void flushMonitoring(long now) {
            if (pendingProduced <= 0) {
                return;
            }

            try (Jedis jedis = jedisPool.getResource()) {
                long elapsedMs = Math.max(now - lastStatsUpdateTime, 1L);
                double recordsPerSecond = pendingProduced * 1000.0d / elapsedMs;

                Pipeline pipeline = jedis.pipelined();
                pipeline.incrBy(key("messages_received"), pendingProduced);
                pipeline.set(key("messages_per_second"), String.format("%.2f", recordsPerSecond));
                pipeline.set(key("last_message_time"), String.valueOf(now));
                pipeline.set(key("last_update_time"), String.valueOf(now));
                pipeline.set(key("status"), "RUNNING");
                pipeline.set(key("producer"), producerName);
                pipeline.sync();

                lastStatsUpdateTime = now;
                pendingProduced = 0L;
            } catch (Exception e) {
                log.warn("Kafka topic monitor flush failed: topic={}, producer={}, pending={}, err={}",
                        topic, producerName, pendingProduced, e.getMessage());
                lastStatsUpdateTime = now;
                pendingProduced = 0L;
            }
        }

        private String key(String suffix) {
            return keyPrefix + suffix;
        }
    }
}
