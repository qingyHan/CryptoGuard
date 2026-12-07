package com.crypto.cognition.config;

import com.crypto.cognition.caselib.PostgresCaseReads;
import com.crypto.cognition.caselib.PostgresReadSocketFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.postgresql.Driver;
import org.postgresql.PGProperty;

import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 认知模块核心 Spring Bean 装配配置类。
 * <p>
 * 绑定 {@link CognitionProperties} 并装配 Java 拥有的案例库持久化连接。
 * </p>
 * @see CognitionProperties
 */
@Configuration
@EnableConfigurationProperties(CognitionProperties.class)
public class CognitionConfig {

    /**
     * 认知侧异步落库共享执行器。队列有界，避免反馈、决策日志和运维诊断
     * 在数据库抖动时无限创建线程或堆积任务。
     */
    @Bean(name = "cognitionAsyncExecutor", destroyMethod = "shutdown")
    public ExecutorService cognitionAsyncExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                2,
                4,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256),
                runnable -> {
                    Thread thread = new Thread(runnable, "cognition-async-writer");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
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
        String socketFactory = PostgresReadSocketFactory.class.getName();
        Properties urlOptions = Driver.parseURL(ds.getUrl(), new Properties());
        if (urlOptions != null && PGProperty.SOCKET_FACTORY.isPresent(urlOptions)
                && !socketFactory.equals(PGProperty.SOCKET_FACTORY.getOrDefault(urlOptions))) {
            throw new IllegalArgumentException("案例库 JDBC URL 不能覆盖限时读取的 socketFactory");
        }
        com.zaxxer.hikari.HikariConfig config = new com.zaxxer.hikari.HikariConfig();
        config.setJdbcUrl(ds.getUrl());
        config.setUsername(ds.getUsername());
        config.setPassword(ds.getPassword());
        config.setDriverClassName(ds.getDriverClassName());
        config.addDataSourceProperty(PGProperty.SOCKET_FACTORY.getName(), socketFactory);
        // 限制连接池大小，避免消耗过多本地 PostgreSQL 资源
        config.setMaximumPoolSize(ds.getMaximumPoolSize());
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
    public JdbcTemplate pgJdbcTemplate(
            @Qualifier("pgDataSource") javax.sql.DataSource pgDataSource) {
        return new JdbcTemplate(pgDataSource);
    }

    @Bean
    public PostgresCaseReads postgresCaseReads(@Qualifier("pgJdbcTemplate") JdbcTemplate jdbc,
                                               CognitionProperties properties) {
        var datasource = properties.getCaselib().getDatasource();
        int concurrency = datasource.getDeadlineReadConcurrency();
        if (concurrency < 1 || concurrency >= datasource.getMaximumPoolSize()) {
            throw new IllegalArgumentException("案例限时读取并发须为正数且小于 PostgreSQL 池容量");
        }
        var shutdownGrace = datasource.getDeadlineReadShutdownGrace();
        if (shutdownGrace.isNegative() || shutdownGrace.isZero()) {
            throw new IllegalArgumentException("案例限时读取停机等待须为正数");
        }
        return new PostgresCaseReads(jdbc, jdbc.getDataSource(), concurrency, shutdownGrace,
                datasource.getDeadlineReadTransportGrace());
    }
}
