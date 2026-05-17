package com.crypto.api.config;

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

/**
 * ClickHouse数据源配置
 * <p>
 * 用于查询ClickHouse中的K线数据和交易数据
 * <p>
 * 注意：使用 @Getter/@Setter 而非 @Data，避免生成 toString() 泄露密码，
 * 同时避免 equals/hashCode 干扰 Spring CGLIB 代理。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Getter
@Setter
@Slf4j
@Configuration
@ConfigurationProperties(prefix = "clickhouse-config")
public class ClickHouseConfig {

    private String url = "jdbc:clickhouse://localhost:8123/crypto_db?serverTimezone=UTC";
    private String username = "default";
    private String password = "";
    private String driverClassName = "com.clickhouse.jdbc.ClickHouseDriver";
    private PoolConfig pool = new PoolConfig();

    @Getter
    @Setter
    public static class PoolConfig {
        private int maximumPoolSize = 10;
        private int minimumIdle = 2;
        private long connectionTimeout = 30000L;
        private long idleTimeout = 600000L;
        private long maxLifetime = 1800000L;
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
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setDriverClassName(driverClassName);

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
    @SuppressWarnings("null")
    public JdbcTemplate clickHouseJdbcTemplate() {
        DataSource dataSource = clickHouseDataSource();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        // [M-A3] 查询超时收紧到 30s（原 300s 太宽松，会让一条慢查询拖垮整个线程池）；
        // 真正长跑的离线任务请走专用 JdbcTemplate / 显式 setQueryTimeout。
        jdbcTemplate.setQueryTimeout(30);
        // [M-A3] fetchSize 默认 0 在 ClickHouse JDBC 下会全量缓冲，大查询直接 OOM；
        // 设为 1000 行/批，配合 LIMIT 兜底（H-A3）保证内存可控。
        jdbcTemplate.setFetchSize(1000);
        log.info("ClickHouse JdbcTemplate配置完成 (queryTimeout=30s, fetchSize=1000)");
        return jdbcTemplate;
    }
}
