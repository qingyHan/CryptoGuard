package com.crypto.flink.sink;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.DqSuspectEvent;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/** 将跨源偏离事件投影为融合引擎可读取的短期 Redis 热信号。 */
@Slf4j
public class TrustDeviationRedisSink implements Sink<DqSuspectEvent> {

    private static final long serialVersionUID = 1L;
    private static final String WRITE_IF_NEWER_SCRIPT = """
            local current = redis.call('GET', KEYS[1])
            local incomingSep = string.find(ARGV[1], '|', 1, true)
            local incomingTs = incomingSep and tonumber(string.sub(ARGV[1], 1, incomingSep - 1))
            if current then
              local currentSep = string.find(current, '|', 1, true)
              local currentTs = currentSep and tonumber(string.sub(current, 1, currentSep - 1))
              if currentTs and incomingTs and currentTs > incomingTs then
                return 0
              end
            end
            redis.call('SETEX', KEYS[1], ARGV[2], ARGV[1])
            return 1
            """;

    private final String redisHost;
    private final int redisPort;
    private final int ttlSeconds;

    public TrustDeviationRedisSink(String redisHost, int redisPort, int ttlSeconds) {
        this.redisHost = redisHost;
        this.redisPort = redisPort;
        this.ttlSeconds = Math.max(1, ttlSeconds);
    }

    @Override
    public SinkWriter<DqSuspectEvent> createWriter(WriterInitContext context) throws IOException {
        return new DeviationSignalWriter(redisHost, redisPort, ttlSeconds);
    }

    private static final class DeviationSignalWriter implements SinkWriter<DqSuspectEvent> {

        private static final int CONNECT_TIMEOUT_MS = 500;
        private final JedisPool jedisPool;
        private final int ttlSeconds;

        private DeviationSignalWriter(String redisHost, int redisPort, int ttlSeconds) {
            JedisPoolConfig config = new JedisPoolConfig();
            config.setMaxTotal(16);
            config.setMaxIdle(8);
            config.setMinIdle(1);
            config.setTestOnBorrow(true);
            config.setTestWhileIdle(true);
            config.setMaxWait(Duration.ofMillis(250));
            this.jedisPool = RedisPoolFactory.create(config, redisHost, redisPort, CONNECT_TIMEOUT_MS);
            this.ttlSeconds = ttlSeconds;
        }

        @Override
        public void write(DqSuspectEvent event, Context context) {
            if (!TrustDeviationRedisSink.isValid(event)) {
                log.warn("忽略无效的跨源偏离信号");
                return;
            }
            String key = RedisKeys.buildTrustDeviationKey(event.getSuspectSource(), event.getSymbol());
            String value = TrustDeviationRedisSink.encodeSignal(event);
            try (Jedis jedis = jedisPool.getResource()) {
                jedis.eval(
                        WRITE_IF_NEWER_SCRIPT,
                        List.of(key),
                        List.of(value, String.valueOf(ttlSeconds)));
            } catch (Exception ex) {
                log.warn("写入跨源偏离热信号失败: key={}, type={}", key, ex.getClass().getSimpleName());
            }
        }

        @Override
        public void flush(boolean endOfInput) {
            // 单条 SETEX 在 write 中同步完成，无待刷新缓冲区。
        }

        @Override
        public void close() {
            jedisPool.close();
        }

    }

    static boolean isValid(DqSuspectEvent event) {
        return event != null
                && event.getTimestamp() > 0L
                && event.getSymbol() != null
                && !event.getSymbol().isBlank()
                && event.getSuspectSource() != null
                && !event.getSuspectSource().isBlank()
                && Double.isFinite(event.getDeviationSigma())
                && event.getDeviationSigma() >= 0.0;
    }

    static String encodeSignal(DqSuspectEvent event) {
        if (!isValid(event)) {
            throw new IllegalArgumentException("偏离事件不满足热信号契约");
        }
        return event.getTimestamp() + "|" + event.getDeviationSigma();
    }
}
