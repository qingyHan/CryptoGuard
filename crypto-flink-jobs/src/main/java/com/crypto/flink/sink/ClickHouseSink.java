package com.crypto.flink.sink;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;

/**
 * 迁移期旧版 K 线表 ClickHouse Sink。
 *
 * <p>JDBC 生命周期、批量重试与 Flink processing-time 定时刷写统一由
 * {@link AbstractClickHouseSinkWriter} 管理；本类只保留 K 线字段映射和按 subtask
 * 隔离的 Redis 监控。写入语义为至少一次，目标表必须按业务键实现幂等合并。</p>
 */
@Slf4j
public class ClickHouseSink implements Sink<KlineData> {

    private static final long serialVersionUID = 1L;
    private static final int BATCH_SIZE = 100;
    private static final long BATCH_INTERVAL_MS = 1000L;

    private final String clickhouseUrl;
    private final String password;
    private final String redisHost;
    private final int redisPort;

    public ClickHouseSink(String clickhouseUrl, String password) {
        this(clickhouseUrl, password, "redis", 6379);
    }

    public ClickHouseSink(String clickhouseUrl, String password, String redisHost, int redisPort) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
        this.redisHost = redisHost;
        this.redisPort = redisPort;
    }

    @Override
    public SinkWriter<KlineData> createWriter(WriterInitContext context) throws IOException {
        int subtaskIndex = context.getTaskInfo().getIndexOfThisSubtask();
        return new ClickHouseSinkWriter(clickhouseUrl, password, redisHost, redisPort,
                subtaskIndex, context.getProcessingTimeService());
    }

    static final class ClickHouseSinkWriter extends AbstractClickHouseSinkWriter<KlineData> {

        private static final BigDecimal MAX_VOLUME = new BigDecimal("99999999999999999999");
        private static final BigDecimal MAX_PRICE = new BigDecimal("9999999999.99999999");
        private static final BigDecimal MAX_QUOTE_VOLUME = new BigDecimal("9999999999999999999999");
        private static final String INSERT_SQL = "INSERT INTO kline_data "
                + "(symbol, interval, open_time, close_time, open, high, low, close, volume, quote_volume, trades) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        private final int subtaskIndex;
        private final String perInstanceRpsKey;
        private final String perInstanceLastWriteKey;
        private final JedisPool jedisPool;
        private long totalWritten;
        private long lastStatsUpdateTime;

        ClickHouseSinkWriter(String clickhouseUrl, String password,
                String redisHost, int redisPort, int subtaskIndex,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, BATCH_SIZE, processingTimeService, BATCH_INTERVAL_MS);
            this.subtaskIndex = subtaskIndex;
            this.perInstanceRpsKey = RedisKeys.buildClickHouseSubtaskMetricKey(
                    subtaskIndex, "writes_per_second");
            this.perInstanceLastWriteKey = RedisKeys.buildClickHouseSubtaskMetricKey(
                    subtaskIndex, "last_write_time");
            this.lastStatsUpdateTime = System.currentTimeMillis();
            this.jedisPool = createMonitoringPool(redisHost, redisPort);
            initializeMonitoringKeys();
        }

        @Override
        public void write(KlineData kline, Context context) throws IOException, InterruptedException {
            if (kline == null || !kline.isValid()) {
                log.warn("Invalid kline skipped by ClickHouse sink (subtask={})", subtaskIndex);
                return;
            }
            super.write(kline, context);
        }

        @Override
        protected String getInsertSql() {
            return INSERT_SQL;
        }

        @Override
        protected String getTableName() {
            return "kline_data";
        }

        @Override
        protected void bindRow(PreparedStatement statement, KlineData kline) throws SQLException {
            statement.setString(1, kline.getSymbol());
            statement.setString(2, kline.getInterval());
            statement.setTimestamp(3, toTimestamp(kline.getOpenTime()));
            statement.setTimestamp(4, toTimestamp(kline.getCloseTime()));
            statement.setBigDecimal(5, safeDecimal(kline.getOpen(), MAX_PRICE));
            statement.setBigDecimal(6, safeDecimal(kline.getHigh(), MAX_PRICE));
            statement.setBigDecimal(7, safeDecimal(kline.getLow(), MAX_PRICE));
            statement.setBigDecimal(8, safeDecimal(kline.getClose(), MAX_PRICE));
            statement.setBigDecimal(9, safeDecimal(kline.getVolume(), MAX_VOLUME));
            statement.setBigDecimal(10, safeDecimal(kline.getQuoteVolume(), MAX_QUOTE_VOLUME));
            statement.setInt(11, kline.getTrades() == null ? 0 : kline.getTrades());
        }

        @Override
        protected void onPostFlush(int written, long elapsedMs) {
            totalWritten += written;
            long now = System.currentTimeMillis();
            long statsElapsedMs = Math.max(1L, now - lastStatsUpdateTime);
            double writesPerSecond = written * 1000.0d / statsElapsedMs;
            lastStatsUpdateTime = now;
            try (Jedis jedis = jedisPool.getResource()) {
                jedis.incrBy(RedisKeys.CLICKHOUSE_RECORDS_WRITTEN, written);
                jedis.set(perInstanceRpsKey,
                        String.format(java.util.Locale.ROOT, "%.2f", writesPerSecond));
                jedis.set(perInstanceLastWriteKey, Long.toString(now));
            } catch (Exception monitoringFailure) {
                log.warn("ClickHouse monitoring update failed (subtask={}): {}",
                        subtaskIndex, monitoringFailure.getMessage());
            }
            log.debug("Committed {} klines (elapsedMs={}, total={}, subtask={})",
                    written, elapsedMs, totalWritten, subtaskIndex);
        }

        @Override
        public void close() throws Exception {
            Exception sinkFailure = null;
            try {
                super.close();
            } catch (Exception failure) {
                sinkFailure = failure;
            } finally {
                try {
                    jedisPool.close();
                } catch (Exception monitoringCloseFailure) {
                    log.warn("JedisPool close failed (subtask={}): {}",
                            subtaskIndex, monitoringCloseFailure.getMessage());
                }
            }
            if (sinkFailure != null) {
                throw sinkFailure;
            }
        }

        static BigDecimal safeDecimal(BigDecimal value, BigDecimal max) {
            if (value == null) {
                return BigDecimal.ZERO;
            }
            BigDecimal plain = new BigDecimal(value.toPlainString());
            if (plain.compareTo(max) > 0) {
                return max;
            }
            if (plain.compareTo(max.negate()) < 0) {
                return max.negate();
            }
            return plain;
        }

        private static JedisPool createMonitoringPool(String redisHost, int redisPort) {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(20);
            poolConfig.setMaxIdle(10);
            poolConfig.setMinIdle(2);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setMaxWait(Duration.ofMillis(3000));
            return RedisPoolFactory.create(poolConfig, redisHost, redisPort, 5000);
        }

        private void initializeMonitoringKeys() {
            try (Jedis jedis = jedisPool.getResource()) {
                long now = System.currentTimeMillis();
                jedis.set(perInstanceRpsKey, "0.0");
                jedis.set(perInstanceLastWriteKey, Long.toString(now));
            } catch (Exception monitoringFailure) {
                log.warn("ClickHouse monitoring initialization failed (subtask={}): {}",
                        subtaskIndex, monitoringFailure.getMessage());
            }
        }
    }
}
