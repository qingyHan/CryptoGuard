package com.crypto.api.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.micrometer.common.lang.NonNull;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.NonNull;

import javax.sql.DataSource;

/**
 * ClickHouse数据源配置
 * 用于查询ClickHouse中的K线数据和交易数据
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Data
@Slf4j
@Configuration
@ConfigurationProperties(prefix = "clickhouse-config")
@SuppressWarnings("null")
public class ClickHouseConfig {

    private String url = "jdbc:clickhouse://localhost:8123/crypto_db";
    private String username = "default";
    private String password = "";
    private String driverClassName = "com.clickhouse.jdbc.ClickHouseDriver";
    private PoolConfig pool = new PoolConfig();

    @Data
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
     * 使用HikariCP作为连接池
     *
     * @return ClickHouse DataSource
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

        // ClickHouse特定配置
        config.addDataSourceProperty("socket_timeout", "300000");
        config.addDataSourceProperty("dataTransferTimeout", "300000");

        // 连接池名称
        config.setPoolName("ClickHouseHikariPool");

        log.info("ClickHouse DataSource configured: {}", url);
        return new HikariDataSource(config);
    }

    /**
     * 配置ClickHouse JdbcTemplate
     * <p>
     * 用于执行ClickHouse查询
     *
     * @return JdbcTemplate实例
     */
    @Bean(name = "clickHouseJdbcTemplate")
    @NonNull
    public JdbcTemplate clickHouseJdbcTemplate() {
        DataSource dataSource = clickHouseDataSource();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.setQueryTimeout(300); // 查询超时5分钟

        log.info("ClickHouse JdbcTemplate configured");
        return jdbcTemplate;
    }
}
