package com.crypto.collector.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import javax.sql.DataSource;

@Configuration
@ConditionalOnProperty(prefix = "collector.fusion.clickhouse", name = "enabled", havingValue = "true")
public class CollectorClickHouseConfig {

    @Bean(name = "collectorClickHouseDataSource")
    public DataSource collectorClickHouseDataSource(
            @Value("${collector.fusion.clickhouse.url}") String url,
            @Value("${collector.fusion.clickhouse.username}") String username,
            @Value("${collector.fusion.clickhouse.password}") String password,
            @Value("${collector.fusion.clickhouse.connection-timeout-ms:1000}") long connectionTimeoutMs,
            @Value("${collector.fusion.clickhouse.validation-timeout-ms:1000}") long validationTimeoutMs,
            @Value("${collector.fusion.clickhouse.max-pool-size:4}") int maxPoolSize) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("collector-clickhouse");
        config.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setConnectionTimeout(Math.max(250L, connectionTimeoutMs));
        config.setValidationTimeout(Math.max(250L, validationTimeoutMs));
        config.setMaximumPoolSize(Math.max(1, Math.min(maxPoolSize, 16)));
        config.setMinimumIdle(0);
        config.setInitializationFailTimeout(-1);
        return new HikariDataSource(config);
    }

    @Bean(name = "collectorClickHouseJdbcTemplate")
    public JdbcTemplate collectorClickHouseJdbcTemplate(
            @Qualifier("collectorClickHouseDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }
}
