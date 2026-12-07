package com.crypto.flink.sink;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Redis Sink (Flink 2.0 API)
 * 将K线数据批量写入Redis，提升性能
 *
 * 优化点：
 * 1. 使用Pipeline批量操作
 * 2. 配置TTL常量化
 * 3. 批量flush机制
 * 4. 连接池优化
 */
@Slf4j
public class RedisSink implements Sink<KlineData> {

    private static final String WRITE_VALUE_IF_NEWER_SCRIPT = """
            local current = redis.call('GET', KEYS[2])
            local incoming = tonumber(ARGV[2])
            if current and tonumber(current) and incoming and tonumber(current) > incoming then
              return 0
            end
            redis.call('SETEX', KEYS[1], ARGV[3], ARGV[1])
            redis.call('SETEX', KEYS[2], ARGV[3], ARGV[2])
            return 1
            """;

    private static final long serialVersionUID = 1L;

    // Redis TTL配置
    private static final int KLINE_TTL_SECONDS = 3600;
    private static final int PRICE_TTL_SECONDS = 60;

    // 批量操作配置
    private static final int BATCH_SIZE = 50;
    private static final long BATCH_INTERVAL_MS = 500;

    // Redis连接池配置
    private static final int POOL_MAX_TOTAL = 50;
    private static final int POOL_MAX_IDLE = 20;
    private static final int POOL_MIN_IDLE = 10;
    private static final long POOL_MAX_WAIT_MS = 3000L;
    private static final int JEDIS_CONNECT_TIMEOUT_MS = 5000;

    private final String redisHost;
    private final int redisPort;

    public RedisSink(String redisHost, int redisPort) {
        this.redisHost = redisHost;
        this.redisPort = redisPort;
    }

    @Override
    public SinkWriter<KlineData> createWriter(WriterInitContext context) throws IOException {
        int subtaskIndex = context.getTaskInfo().getIndexOfThisSubtask();
        return new RedisSinkWriter(redisHost, redisPort, subtaskIndex);
    }

    private static class RedisSinkWriter implements SinkWriter<KlineData> {

        private final int subtaskIndex;

        private JedisPool jedisPool;
        private final ScheduledExecutorService flushScheduler;
        private List<KlineData> buffer;
        private long lastFlushTime;

        public RedisSinkWriter(String redisHost, int redisPort, int subtaskIndex) {
            this.subtaskIndex = subtaskIndex;

            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(POOL_MAX_TOTAL);
            poolConfig.setMaxIdle(POOL_MAX_IDLE);
            poolConfig.setMinIdle(POOL_MIN_IDLE);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setTestOnReturn(false);
            poolConfig.setTestWhileIdle(true);
            poolConfig.setMaxWait(Duration.ofMillis(POOL_MAX_WAIT_MS));

            jedisPool = RedisPoolFactory.create(poolConfig, redisHost, redisPort, JEDIS_CONNECT_TIMEOUT_MS);
            flushScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "flink-redis-flush-" + subtaskIndex);
                thread.setDaemon(true);
                return thread;
            });

            buffer = new ArrayList<>(BATCH_SIZE);
            lastFlushTime = System.currentTimeMillis();
            flushScheduler.scheduleAtFixedRate(() -> {
                synchronized (RedisSinkWriter.this) {
                    try {
                        flush();
                    } catch (IOException e) {
                        log.error("定时刷新 Redis sink 失败 (subtask={})", subtaskIndex, e);
                    }
                }
            }, BATCH_INTERVAL_MS, BATCH_INTERVAL_MS, TimeUnit.MILLISECONDS);

            log.info("Redis连接池已建立 (subtask={}, 批次大小={}, 间隔={}ms): {}:{}",
                    subtaskIndex, BATCH_SIZE, BATCH_INTERVAL_MS, redisHost, redisPort);
        }

        @Override
        public synchronized void write(KlineData klineData, Context context) throws IOException {
            if (klineData == null || !klineData.isValid()) {
                log.warn("无效的K线数据，已跳过");
                return;
            }

            buffer.add(klineData);

            long currentTime = System.currentTimeMillis();
            boolean sizeExceeded = buffer.size() >= BATCH_SIZE;
            boolean timeExceeded = (currentTime - lastFlushTime) >= BATCH_INTERVAL_MS;

            if (sizeExceeded || timeExceeded) {
                flush();
                lastFlushTime = currentTime;
            }
        }

        @Override
        public synchronized void flush(boolean endOfInput) throws IOException {
            flush();
        }

        /**
         * 使用Pipeline批量flush数据到Redis
         */
        private void flush() throws IOException {
            if (buffer.isEmpty()) {
                return;
            }

            try (Jedis jedis = jedisPool.getResource()) {
                Pipeline pipeline = jedis.pipelined();

                for (KlineData klineData : buffer) {
                    String klineKey = RedisKeys.buildKlineKey(klineData.getSymbol(), klineData.getInterval());
                    String klineTimeKey = RedisKeys.buildKlineEventTimeKey(
                            klineData.getSymbol(), klineData.getInterval());
                    String klineValue = JsonUtil.toJson(klineData);
                    long eventTime = klineData.getCloseTime() == null
                            ? System.currentTimeMillis()
                            : DateTimeUtil.utcDateTimeToTimestamp(klineData.getCloseTime());

                    if (klineValue != null) {
                        pipeline.eval(WRITE_VALUE_IF_NEWER_SCRIPT,
                                List.of(klineKey, klineTimeKey),
                                List.of(klineValue, String.valueOf(eventTime),
                                        String.valueOf(KLINE_TTL_SECONDS)));
                    }
                    String priceKey = RedisKeys.buildPriceKey(klineData.getSymbol());
                    String priceTimeKey = RedisKeys.buildPriceEventTimeKey(klineData.getSymbol());
                    String priceValue = String.format("{\"price\":\"%s\",\"time\":%d}",
                            klineData.getClose(), eventTime);
                    pipeline.eval(WRITE_VALUE_IF_NEWER_SCRIPT,
                            List.of(priceKey, priceTimeKey),
                            List.of(priceValue, String.valueOf(eventTime),
                                    String.valueOf(PRICE_TTL_SECONDS)));
                }

                pipeline.sync();
                buffer.clear();

            } catch (Exception e) {
                throw new IOException("刷新K线数据到Redis失败，已中止当前 sink 以触发恢复", e);
            }
        }

        @Override
        public void close() throws Exception {
            flushScheduler.shutdownNow();
            try {
                flushScheduler.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Exception flushFailure = null;
            try {
                flush();
            } catch (Exception flushErr) {
                flushFailure = flushErr;
                log.warn("close 阶段 flush 失败 (subtask={}): {}", subtaskIndex, flushErr.getMessage());
            }

            if (jedisPool != null && !jedisPool.isClosed()) {
                jedisPool.close();
            }
            log.info("Redis连接池已关闭 (subtask={})", subtaskIndex);
            if (flushFailure != null) {
                throw flushFailure;
            }
        }
    }
}
