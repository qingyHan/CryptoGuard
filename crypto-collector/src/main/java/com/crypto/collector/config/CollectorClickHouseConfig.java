package com.crypto.collector.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

@Configuration
@ConditionalOnProperty(prefix = "collector.fusion.clickhouse", name = "enabled", havingValue = "true")
public class CollectorClickHouseConfig {

    @Bean(name = "collectorClickHouseDataSource")
    public DataSource collectorClickHouseDataSource(
            @Value("${collector.fusion.clickhouse.url}") String url,
            @Value("${collector.fusion.clickhouse.username}") String username,
            @Value("${collector.fusion.clickhouse.password}") String password) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
        dataSource.setUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        return dataSource;
    }

    @Bean(name = "collectorClickHouseJdbcTemplate")
    public JdbcTemplate collectorClickHouseJdbcTemplate(
            @Qualifier("collectorClickHouseDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }
}
