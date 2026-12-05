package com.crypto.api.config;

import com.crypto.api.cognition.outbound.ClickHouseReportArchive;
import com.crypto.api.repository.ClickHouseMonitoringTrends;
import com.crypto.api.repository.QuoteReferenceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.time.Duration;

/**
 * ClickHouse数据源配置
 * <p>
 * 用于查询ClickHouse中的K线数据和交易数据
 * <p>
 * 注意：使用 @Getter/@Setter 而非 @Data，避免生成 toString() 泄露密码，
 * 同时避免 equals/hashCode 干扰 Spring CGLIB 代理。
 */
@Getter
@Setter
@Slf4j
@Configuration
@ConfigurationProperties(prefix = "clickhouse-config")
public class ClickHouseConfig {

    private static final int MIN_POOL_TIMEOUT_MS = 250;
    private static final int MAX_QUOTE_REFERENCE_TIMEOUT_MS = 1_000;
    private static final int MAX_QUOTE_REFERENCE_CONCURRENCY = 2;
    private static final Duration MAX_MONITORING_TREND_TIMEOUT = Duration.ofSeconds(10);

    private String url = "jdbc:clickhouse://localhost:8123/crypto_db?serverTimezone=UTC";
    private String username = "default";
    private String password = "";
    private String driverClassName = "com.clickhouse.jdbc.ClickHouseDriver";
    private PoolConfig pool = new PoolConfig();
    private QuoteReferenceConfig quoteReference = new QuoteReferenceConfig();
    private MonitoringTrendConfig monitoringTrend = new MonitoringTrendConfig();

    @Getter
    @Setter
    public static class PoolConfig {
        private int maximumPoolSize = 10;
        private int minimumIdle = 2;
        private long connectionTimeout = 30000L;
        private long idleTimeout = 600000L;
        private long maxLifetime = 1800000L;
    }

    @Getter
    @Setter
    public static class QuoteReferenceConfig {
        private int timeoutMs = 750;
        private int maxConcurrency = MAX_QUOTE_REFERENCE_CONCURRENCY;
    }

    @Getter
    @Setter
    public static class MonitoringTrendConfig {
        private Duration timeout = Duration.ofSeconds(5);
        private Duration acquireTimeout = Duration.ofSeconds(1);
        private Duration socketTimeout = Duration.ofSeconds(2);
        private int maxConcurrency = 4;
    }

    /**
     * 配置ClickHouse数据源
     * <p>
     * 使用HikariCP作为连接池，配置连接池参数和ClickHouse特定属性。
     * 连接池配置包括：最大连接数、最小空闲连接数、连接超时时间等。
     *
     * @return ClickHouse数据源实例
     */
    @Bean(name = "clickHouseDataSource")
    public DataSource clickHouseDataSource() {
        HikariConfig config = connectionConfig();

        // 连接池配置
        config.setMaximumPoolSize(pool.getMaximumPoolSize());
        config.setMinimumIdle(pool.getMinimumIdle());
        config.setConnectionTimeout(pool.getConnectionTimeout());
        config.setIdleTimeout(pool.getIdleTimeout());
        config.setMaxLifetime(pool.getMaxLifetime());
        // 避免启动瞬时依赖抖动导致服务直接退出，连接池后台重试建立连接
        config.setInitializationFailTimeout(-1L);

        // ClickHouse特定配置
        config.addDataSourceProperty("socket_timeout", "300000");
        config.addDataSourceProperty("dataTransferTimeout", "300000");

        // 设置连接池名称，便于监控和日志追踪
        config.setPoolName("ClickHouseHikariPool");
        log.info("ClickHouse数据源配置完成：{}", url);
        return new HikariDataSource(config);
    }

    /**
     * 配置ClickHouse JdbcTemplate
     * <p>
     * 创建JdbcTemplate实例用于执行ClickHouse查询操作。
     * 设置查询超时时间为5分钟（300秒），适用于大数据量查询场景。
     *
     * @return JdbcTemplate实例
     */
    @Bean(name = "clickHouseJdbcTemplate")
    public JdbcTemplate clickHouseJdbcTemplate() {
        DataSource dataSource = clickHouseDataSource();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        // 查询超时收紧到 30s（原 300s 太宽松，会让一条慢查询拖垮整个线程池）；
        // 真正长跑的离线任务请走专用 JdbcTemplate / 显式 setQueryTimeout。
        jdbcTemplate.setQueryTimeout(30);
        // fetchSize 默认 0 在 ClickHouse JDBC 下会全量缓冲，大查询直接 OOM；
        // 设为 1000 行/批，配合 LIMIT 兜底保证内存可控。
        jdbcTemplate.setFetchSize(1000);
        log.info("ClickHouse JdbcTemplate配置完成 (queryTimeout=30s, fetchSize=1000)");
        return jdbcTemplate;
    }

    // 交互式读取池的瞬时饱和由请求边界处理，不参与实例就绪检查。
    @Bean(autowireCandidate = false)
    public HikariDataSource clickHouseMonitoringTrendDataSource() {
        Duration timeout = monitoringTrend.getTimeout();
        Duration acquire = monitoringTrend.getAcquireTimeout();
        Duration socket = monitoringTrend.getSocketTimeout();
        if (acquire.toMillis() < MIN_POOL_TIMEOUT_MS || socket.toMillis() < MIN_POOL_TIMEOUT_MS
                || acquire.plus(socket).compareTo(timeout) >= 0 || timeout.compareTo(MAX_MONITORING_TREND_TIMEOUT) > 0
                || monitoringTrend.getMaxConcurrency() < 1) {
            throw new IllegalArgumentException("监控趋势连接与套接字超时至少为 250ms，总和须小于请求期限，"
                    + "请求期限最多为 10s，并发须为正数");
        }
        HikariConfig config = connectionConfig();
        config.setPoolName("ClickHouseMonitoringTrendPool");
        config.setMaximumPoolSize(monitoringTrend.getMaxConcurrency());
        config.setMinimumIdle(0);
        config.setInitializationFailTimeout(-1L);
        config.setConnectionTimeout(acquire.toMillis());
        config.setValidationTimeout(acquire.toMillis());
        config.addDataSourceProperty("connect_timeout", Math.toIntExact(acquire.toMillis()));
        config.addDataSourceProperty("socket_timeout", Math.toIntExact(socket.toMillis()));
        config.addDataSourceProperty("retry", 0);
        config.addDataSourceProperty("failover", 0);
        return new HikariDataSource(config);
    }

    @Bean
    public ClickHouseMonitoringTrends clickHouseMonitoringTrends() {
        HikariDataSource dataSource = clickHouseMonitoringTrendDataSource();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Duration queryBudget = monitoringTrend.getTimeout().minus(monitoringTrend.getAcquireTimeout());
        jdbc.setQueryTimeout(Math.toIntExact(Math.ceilDiv(queryBudget.toMillis(), 1_000)));
        return new ClickHouseMonitoringTrends(jdbc, dataSource.getMaximumPoolSize(), monitoringTrend.getTimeout());
    }

    @Bean
    public QuoteReferenceRepository quoteReferenceRepository() {
        int timeoutMs = quoteReference.getTimeoutMs();
        int concurrency = quoteReference.getMaxConcurrency();
        if (timeoutMs < MIN_POOL_TIMEOUT_MS || timeoutMs > MAX_QUOTE_REFERENCE_TIMEOUT_MS) {
            throw new IllegalArgumentException("clickhouse-config.quote-reference.timeout-ms 必须为 250–1000");
        }
        if (concurrency < 1 || concurrency > MAX_QUOTE_REFERENCE_CONCURRENCY) {
            throw new IllegalArgumentException("clickhouse-config.quote-reference.max-concurrency 必须为 1–2");
        }
        HikariConfig config = connectionConfig();
        config.setPoolName("ClickHouseQuoteReferencePool");
        config.setMaximumPoolSize(concurrency);
        config.setMinimumIdle(0);
        config.setInitializationFailTimeout(-1L);
        config.setConnectionTimeout(timeoutMs);
        config.setValidationTimeout(timeoutMs);
        config.addDataSourceProperty("connect_timeout", timeoutMs);
        config.addDataSourceProperty("socket_timeout", timeoutMs);
        config.addDataSourceProperty("retry", 0);
        config.addDataSourceProperty("failover", 0);
        return new QuoteReferenceRepository(config, timeoutMs);
    }

    @Bean
    public ClickHouseReportArchive clickHouseReportArchive(ObjectMapper mapper) {
        return new ClickHouseReportArchive(url, username, password, mapper);
    }

    private HikariConfig connectionConfig() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setDriverClassName(driverClassName);
        return config;
    }
}
