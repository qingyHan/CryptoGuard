package com.crypto.flink.sink;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.KlineData;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.lineage.MarketDataJdbc;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.IOException;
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
            CanonicalKlineContract.require(kline);
            super.write(kline, context);
        }

        @Override
        protected String getInsertSql() {
            return MarketDataJdbc.LEGACY_KLINE_INSERT;
        }

        @Override
        protected String getTableName() {
            return "kline_data";
        }

        @Override
        protected void bindRow(PreparedStatement statement, KlineData kline) throws SQLException {
            MarketDataJdbc.bindLegacy(statement, kline);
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
