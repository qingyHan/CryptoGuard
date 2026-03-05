package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.IOException;
import java.sql.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * ClickHouse Sink (Flink 2.0 API)
 * 将K线数据批量写入ClickHouse，提升性能
 *
 * 优化点：
 * 1. 批量插入（BATCH_SIZE=100）
 * 2. 定时flush机制（1秒）
 * 3. PreparedStatement复用
 * 4. 事务控制
 * 5. 异常降级策略
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class ClickHouseSink implements Sink<KlineData> {

    private static final long serialVersionUID = 1L;

    // 批量插入配置
    private static final int BATCH_SIZE = 100;
    private static final long BATCH_INTERVAL_MS = 1000;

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
        return new ClickHouseSinkWriter(clickhouseUrl, password, redisHost, redisPort);
    }

    /**
     * ClickHouse SinkWriter
     */
    // Decimal(28,8) max = 9.999...E+19; Decimal(30,8) for quote_volume
    private static final java.math.BigDecimal MAX_VOLUME      = new java.math.BigDecimal("99999999999999999999"); // 20 integer digits
    private static final java.math.BigDecimal MAX_PRICE       = new java.math.BigDecimal("9999999999.99999999");  // 10 integer digits
    private static final java.math.BigDecimal MAX_QUOTE_VOL   = new java.math.BigDecimal("9999999999999999999999"); // 22 integer digits

    /**
     * 安全BigDecimal：避免科学计数法 + 防止超出ClickHouse精度
     */
    private static java.math.BigDecimal safeBD(java.math.BigDecimal v, java.math.BigDecimal max) {
        if (v == null) return java.math.BigDecimal.ZERO;
        // 转为普通字符串避免科学计数法（e.g. 1.23E+18 → 1230000000000000000）
        v = new java.math.BigDecimal(v.toPlainString());
        if (v.compareTo(max) > 0) { return max; }
        if (v.compareTo(max.negate()) < 0) { return max.negate(); }
        return v;
    }

    private static class ClickHouseSinkWriter implements SinkWriter<KlineData> {

        private final String clickhouseUrl;
        private final String password;
        private final String redisHost;
        private final int redisPort;
        private Connection connection;
        private PreparedStatement preparedStatement;
        private JedisPool jedisPool;
        private List<KlineData> buffer;
        private long lastFlushTime;
        private long totalWritten = 0L;
        private long lastStatsUpdateTime = System.currentTimeMillis();

        public ClickHouseSinkWriter(String clickhouseUrl, String password, String redisHost, int redisPort) {
            this.clickhouseUrl = clickhouseUrl;
            this.password = password;
            this.redisHost = redisHost;
            this.redisPort = redisPort;
            this.buffer = new ArrayList<>(BATCH_SIZE);
            this.lastFlushTime = System.currentTimeMillis();

            // Lazy init: ClickHouse 连接延迟到首次 flush 时建立（establishConnection 内部有状态检查）
            // 避免构造函数 throw RuntimeException 导致 Flink Task 永久 RESTARTING
            initRedisMonitoring();
            log.info("ClickHouseSinkWriter 初始化完成，批量模式 (批次大小={}, 间隔={}ms): {}",
                    BATCH_SIZE, BATCH_INTERVAL_MS, clickhouseUrl);
        }

        private void initRedisMonitoring() {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(20);
            poolConfig.setMaxIdle(10);
            poolConfig.setMinIdle(2);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setMaxWait(Duration.ofMillis(3000));
            jedisPool = new JedisPool(poolConfig, redisHost, redisPort, 5000);
            try (Jedis jedis = jedisPool.getResource()) {
                long now = System.currentTimeMillis();
                // 不重置累计计数器，使用 INCRBY 保持多并行实例一致性
                jedis.set("monitor:clickhouse:writes_per_second", "0.0");
                jedis.set("monitor:clickhouse:last_write_time", String.valueOf(now));
            } catch (Exception e) {
                log.warn("初始化ClickHouse监控失败: {}", e.getMessage());
            }
        }

        /**
         * 建立ClickHouse连接
         */
        private void establishConnection() throws SQLException {
            if (connection != null && !connection.isClosed()) {
                return;
            }

            // 关闭旧的 PreparedStatement 和 Connection（若存在）
            closeQuietly(preparedStatement);
            closeQuietly(connection);

            Properties properties = new Properties();
            properties.setProperty("user", "default");

            // 使用构造函数传入的password
            if (password != null && !password.isEmpty()) {
                properties.setProperty("password", password);
            }

            try {
                Class.forName("com.clickhouse.jdbc.ClickHouseDriver");
            } catch (ClassNotFoundException e) {
                throw new SQLException("ClickHouse JDBC驱动未找到", e);
            }

            connection = DriverManager.getConnection(clickhouseUrl, properties);
            // ClickHouse 不支持事务，保持 autoCommit = true

            String insertSql = "INSERT INTO kline_data " +
                    "(symbol, interval, open_time, close_time, open, high, low, close, volume, quote_volume, trades) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            preparedStatement = connection.prepareStatement(insertSql);

            log.info("ClickHouse连接已重新建立");
        }

        private static void closeQuietly(AutoCloseable closeable) {
            if (closeable != null) {
                try { closeable.close(); } catch (Exception ignore) { /* ignore */ }
            }
        }

        @Override
        public void write(KlineData klineData, Context context) throws IOException {
            if (klineData == null || !klineData.isValid()) {
                log.warn("无效的K线数据，已跳过");
                return;
            }

            buffer.add(klineData);

            long currentTime = System.currentTimeMillis();
            boolean sizeExceeded = buffer.size() >= BATCH_SIZE;
            boolean timeExceeded = (currentTime - lastFlushTime) >= BATCH_INTERVAL_MS;

            if (sizeExceeded || timeExceeded) {
                // 容错：ClickHouse 写入异常不应传播为 IOException 导致 Flink 整个 Task 崩溃
                // 降级策略在 flush() 内部完成，数据丢失优于作业全面重启
                flush();
                lastFlushTime = currentTime;
            }
        }

        @Override
        public void flush(boolean endOfInput) throws IOException {
            flush();
        }

        /**
         * 批量flush数据到ClickHouse
         */
        private void flush() {
            if (buffer.isEmpty()) {
                return;
            }

            try {
                establishConnection();

                int count = 0;
                for (KlineData klineData : buffer) {
                    preparedStatement.setString(1, klineData.getSymbol());
                    preparedStatement.setString(2, klineData.getInterval());
                    preparedStatement.setTimestamp(3, Timestamp.valueOf(klineData.getOpenTime()));
                    preparedStatement.setTimestamp(4, Timestamp.valueOf(klineData.getCloseTime()));
                    preparedStatement.setBigDecimal(5, safeBD(klineData.getOpen(), MAX_PRICE));
                    preparedStatement.setBigDecimal(6, safeBD(klineData.getHigh(), MAX_PRICE));
                    preparedStatement.setBigDecimal(7, safeBD(klineData.getLow(), MAX_PRICE));
                    preparedStatement.setBigDecimal(8, safeBD(klineData.getClose(), MAX_PRICE));
                    preparedStatement.setBigDecimal(9, safeBD(klineData.getVolume(), MAX_VOLUME));
                    preparedStatement.setBigDecimal(10, safeBD(klineData.getQuoteVolume(), MAX_QUOTE_VOL));
                    preparedStatement.setInt(11, klineData.getTrades());

                    preparedStatement.addBatch();
                    count++;
                }

                int[] results = preparedStatement.executeBatch();
                totalWritten += results.length;
                long now = System.currentTimeMillis();
                updateClickHouseMonitoring(results.length, now);

                log.info("批量插入 {} 条K线记录到ClickHouse (实际: {}, 累计: {})",
                        count, results.length, totalWritten);

                buffer.clear();

            } catch (Exception e) {
                log.error("批量插入K线数据到ClickHouse失败: {}", e.getMessage(), e);

                // ClickHouse 不支持事务，无需 rollback，直接重置连接
                closeQuietly(preparedStatement);
                closeQuietly(connection);
                connection = null;
                preparedStatement = null;

                fallbackInsert();
            }
        }

        /**
         * 降级策略：逐条插入
         */
        private void fallbackInsert() {
            log.warn("降级为单条插入模式");
            try {
                establishConnection(); // 重新建立连接
            } catch (SQLException e) {
                log.error("降级插入时无法重新建立连接: {}", e.getMessage());
                buffer.clear();
                return;
            }
            int successCount = 0;
            int failureCount = 0;
            for (KlineData klineData : buffer) {
                try {
                    preparedStatement.setString(1, klineData.getSymbol());
                    preparedStatement.setString(2, klineData.getInterval());
                    preparedStatement.setTimestamp(3, Timestamp.valueOf(klineData.getOpenTime()));
                    preparedStatement.setTimestamp(4, Timestamp.valueOf(klineData.getCloseTime()));
                    preparedStatement.setBigDecimal(5, safeBD(klineData.getOpen(), MAX_PRICE));
                    preparedStatement.setBigDecimal(6, safeBD(klineData.getHigh(), MAX_PRICE));
                    preparedStatement.setBigDecimal(7, safeBD(klineData.getLow(), MAX_PRICE));
                    preparedStatement.setBigDecimal(8, safeBD(klineData.getClose(), MAX_PRICE));
                    preparedStatement.setBigDecimal(9, safeBD(klineData.getVolume(), MAX_VOLUME));
                    preparedStatement.setBigDecimal(10, safeBD(klineData.getQuoteVolume(), MAX_QUOTE_VOL));
                    preparedStatement.setInt(11, klineData.getTrades());

                    preparedStatement.executeUpdate();
                    successCount++;

                } catch (Exception e) {
                    log.error("单条K线数据插入失败: {} - {}",
                            klineData.getSymbol(), e.getMessage());
                    failureCount++;
                }
            }

            totalWritten += successCount;
            log.info("降级插入完成: 成功={}, 失败={}, 累计={}", successCount, failureCount, totalWritten);
            updateClickHouseMonitoring(successCount, System.currentTimeMillis());
            buffer.clear();
        }

        private void updateClickHouseMonitoring(int written, long now) {
            if (written <= 0 || jedisPool == null) {
                return;
            }
            long elapsed = now - lastStatsUpdateTime;
            double rps = elapsed > 0 ? (written * 1000.0) / elapsed : 0.0;
            lastStatsUpdateTime = now;
            try (Jedis jedis = jedisPool.getResource()) {
                jedis.incrBy("monitor:clickhouse:records_written", written);
                jedis.set("monitor:clickhouse:writes_per_second", String.format("%.2f", rps));
                jedis.set("monitor:clickhouse:last_write_time", String.valueOf(now));
            } catch (Exception e) {
                log.warn("更新ClickHouse监控失败: {}", e.getMessage());
            }
        }

        @Override
        public void close() throws Exception {
            flush();

            try {
                if (preparedStatement != null) {
                    preparedStatement.close();
                }
            } catch (Exception e) {
                log.warn("关闭PreparedStatement失败: {}", e.getMessage());
            }
            try {
                if (connection != null) {
                    connection.close();
                }
            } catch (Exception e) {
                log.warn("关闭Connection失败: {}", e.getMessage());
            }
            try {
                if (jedisPool != null && !jedisPool.isClosed()) {
                    jedisPool.close();
                }
            } catch (Exception e) {
                log.warn("关闭JedisPool失败: {}", e.getMessage());
            }
            log.info("ClickHouse连接已关闭");
        }
    }
}
