package com.crypto.cognition.config;

import com.crypto.cognition.llm.impl.HttpLlmClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 认知模块核心 Spring Bean 装配配置类。
 * <p>
 * 绑定 {@link CognitionProperties} 配置属性，动态实例化并向容器注册
 * {@code primaryClient} 与 {@code secondaryClient} 实例，支持 LLM 网关的双模型热降级。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 * @see CognitionProperties
 * @see HttpLlmClient
 */
@Configuration
@EnableConfigurationProperties(CognitionProperties.class)
@SuppressWarnings("deprecation") // Legacy Java LLM clients remain configurable until Python sidecar fully owns LLM calls.
public class CognitionConfig {

    /**
     * 注册主分析大模型 HTTP 客户端。
     *
     * @param properties 认知模块配置参数
     * @return 实例化后的主模型 HTTP 客户端
     */
    @Bean(name = "primaryClient")
    public HttpLlmClient primaryClient(CognitionProperties properties) {
        CognitionProperties.HttpClientProperties p = properties.getLlm().getPrimary();
        return new HttpLlmClient(
                p.getModel(),
                p.getApiKey(),
                p.getApiUrl(),
                p.getTimeoutSeconds(),
                p.getMaxRetries()
        );
    }

    /**
     * 注册次级降级大模型 HTTP 客户端。
     *
     * @param properties 认知模块配置参数
     * @return 实例化后的备用模型 HTTP 客户端
     */
    @Bean(name = "secondaryClient")
    public HttpLlmClient secondaryClient(CognitionProperties properties) {
        CognitionProperties.HttpClientProperties s = properties.getLlm().getSecondary();
        return new HttpLlmClient(
                s.getModel(),
                s.getApiKey(),
                s.getApiUrl(),
                s.getTimeoutSeconds(),
                s.getMaxRetries()
        );
    }

    /**
     * 注册 PostgreSQL 数据源，供 pgvector 向量检索案例库使用。
     *
     * @param properties 认知模块配置参数
     * @return 实例化后的 PostgreSQL 数据源
     */
    @Bean(name = "pgDataSource")
    public javax.sql.DataSource pgDataSource(CognitionProperties properties) {
        CognitionProperties.PgDataSourceProperties ds = properties.getCaselib().getDatasource();
        com.zaxxer.hikari.HikariConfig config = new com.zaxxer.hikari.HikariConfig();
        config.setJdbcUrl(ds.getUrl());
        config.setUsername(ds.getUsername());
        config.setPassword(ds.getPassword());
        config.setDriverClassName(ds.getDriverClassName());
        // 限制连接池大小，避免消耗过多本地 PostgreSQL 资源
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(2);
        config.setConnectionTimeout(5000); // 5秒超时
        config.setIdleTimeout(600000); // 10分钟
        return new com.zaxxer.hikari.HikariDataSource(config);
    }

    /**
     * 注册 PostgreSQL JdbcTemplate，用于执行 pgvector 案例库的相关 SQL。
     *
     * @param pgDataSource PostgreSQL 数据源
     * @return 实例化后的 JdbcTemplate
     */
    @Bean(name = "pgJdbcTemplate")
    public org.springframework.jdbc.core.JdbcTemplate pgJdbcTemplate(
            @org.springframework.beans.factory.annotation.Qualifier("pgDataSource") javax.sql.DataSource pgDataSource) {
        return new org.springframework.jdbc.core.JdbcTemplate(pgDataSource);
    }
}
