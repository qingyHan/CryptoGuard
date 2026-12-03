package com.crypto.api.config;

import com.alibaba.druid.pool.DruidDataSource;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.impl.StrategyServiceImpl;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * C-03：自建的 SqlSessionFactory 此前没有注入 GlobalConfig，yml 中的逻辑删除配置不生效——删除策略是物理删除；
 * Druid 连接池参数写死在代码里，yml 的 spring.datasource.druid.* 不生效。
 */
@Tag("integration")
@DisplayName("MySQL 数据源与 MyBatis 全局配置（C-03）")
@SuppressWarnings("resource")
class MysqlDataSourceConfigIntegrationTest {

    private static final String ROOT_PASSWORD = "c03-test-root-password";
    private static final Path MIGRATIONS = Path.of("..", "docker", "mysql", "migrations").toAbsolutePath().normalize();

    private static GenericContainer<?> mysql;
    private static String url;
    private static JdbcTemplate root;

    @BeforeAll
    static void start() {
        mysql = new GenericContainer<>(
                "mysql:8.0.46@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b")
                .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASSWORD)
                .withEnv("MYSQL_ROOT_HOST", "%")
                .withEnv("MYSQL_DATABASE", "crypto_analysis")
                .withExposedPorts(3306)
                .waitingFor(Wait.forLogMessage(".*port: 3306  MySQL Community Server.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(3)));
        mysql.start();
        url = "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306)
                + "/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        root = new JdbcTemplate(new DriverManagerDataSource(url, "root", ROOT_PASSWORD));
        root.execute("CREATE USER IF NOT EXISTS 'migration_runner'@'%' IDENTIFIED BY 'c03-ddl'");
        root.execute("GRANT ALL PRIVILEGES ON crypto_analysis.* TO 'migration_runner'@'%'");
        Flyway.configure().dataSource(url, "migration_runner", "c03-ddl")
                .locations("filesystem:" + MIGRATIONS).cleanDisabled(true).load().migrate();
    }

    @AfterAll
    static void stop() {
        if (mysql != null) {
            mysql.stop();
        }
    }

    private static MysqlDataSourceConfig config() {
        MysqlDataSourceConfig config = new MysqlDataSourceConfig();
        config.setUrl(url);
        config.setUsername("root");
        config.setPassword(ROOT_PASSWORD);
        return config;
    }

    @Test
    @DisplayName("删除策略为逻辑删除：行仍在、is_deleted=1，按 id 与统计都不再看到")
    void deletingAStrategyIsALogicalDelete() throws Exception {
        MysqlDataSourceConfig config = config();
        DruidDataSource dataSource = (DruidDataSource) config.mysqlDataSource(new DruidConfigProperties());
        try {
            SqlSessionFactory factory = config.mysqlSqlSessionFactory(dataSource, new MybatisPlusInterceptor());
            factory.getConfiguration().addMapper(StrategyConfigMapper.class);
            SqlSessionTemplate session = new SqlSessionTemplate(factory);
            StrategyConfigMapper mapper = session.getMapper(StrategyConfigMapper.class);

            StrategyConfig strategy = new StrategyConfig();
            strategy.setStrategyName("c03");
            strategy.setStrategyType("PRICE_CHANGE");
            strategy.setSymbols("BTC-USDT");
            strategy.setEnabled(true);
            strategy.setParameters(Map.of("threshold", 1));
            strategy.setTenantId(1L);
            strategy.setVisibility("PRIVATE");
            mapper.insert(strategy);
            Long id = strategy.getId();

            assertThat(mapper.deleteById(id)).isEqualTo(1);

            assertThat(root.queryForObject("SELECT is_deleted FROM strategy_config WHERE id = ?", Integer.class, id))
                    .as("行仍在，标为已删除").isEqualTo(1);
            assertThat(mapper.selectById(id)).isNull();
            List<Map<String, Object>> counts = mapper.countByType(1L, null, true);
            assertThat(counts).noneMatch(row -> "PRICE_CHANGE".equals(row.get("type")));
        } finally {
            dataSource.close();
        }
    }

    @Test
    @DisplayName("配置修改和启停递增版本，并发的触发统计独立累加")
    void strategyConfigurationAndTriggersUseSeparateUpdates() throws Exception {
        MysqlDataSourceConfig config = config();
        DruidDataSource dataSource = (DruidDataSource) config.mysqlDataSource(new DruidConfigProperties());
        var authentication = new UsernamePasswordAuthenticationToken("strategy-owner", null, List.of());
        authentication.setDetails(AuthContext.builder().tenantId(1L).userId(7L).roles(List.of("ROLE_USER")).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try (var worker = Executors.newSingleThreadExecutor()) {
            SqlSessionFactory factory = config.mysqlSqlSessionFactory(dataSource, new MybatisPlusInterceptor());
            factory.getConfiguration().addMapper(StrategyConfigMapper.class);
            StrategyConfigMapper mapper = new SqlSessionTemplate(factory).getMapper(StrategyConfigMapper.class);
            var transaction = new TransactionTemplate(config.mysqlTransactionManager(dataSource));
            var service = new StrategyServiceImpl(mapper, null);
            StrategyDTO draft = StrategyDTO.builder().strategyName("c03-strategy-version").strategyType("PRICE_SPIKE")
                    .symbols("*").parameters(Map.of("threshold", 5, "timeWindow", 60))
                    .enabled(true).description("保留原描述").build();
            StrategyConfig created = transaction.execute(status -> service.createStrategy(draft));
            assertThat(created).isNotNull();
            assertThat(created.getVersion()).isEqualTo(1);
            Long id = created.getId();
            root.update("UPDATE strategy_config SET version = NULL, trigger_count = NULL WHERE id = ?", id);

            assertThat(service.updateTriggerInfo(id)).isTrue();
            StrategyConfig legacy = mapper.selectById(id);
            assertThat(legacy.getVersion()).isNull();
            assertThat(legacy.getTriggerCount()).isEqualTo(1L);

            draft.setParameters(Map.of("threshold", 7, "timeWindow", 60));
            draft.setEnabled(null);
            draft.setDescription(null);
            var triggerStarted = new CompletableFuture<Void>();
            Future<Boolean> triggerWrite = transaction.execute(status -> {
                StrategyConfig saved = service.updateStrategy(id, draft);
                assertThat(saved.getVersion()).isEqualTo(2);
                assertThat(saved.getEnabled()).isTrue();
                assertThat(saved.getDescription()).isEqualTo("保留原描述");
                assertThat(saved.getParameters()).isEqualTo(draft.getParameters());
                Future<Boolean> queued = worker.submit(() -> transaction.execute(triggerStatus -> {
                    triggerStarted.complete(null);
                    return service.updateTriggerInfo(id);
                }));
                triggerStarted.orTimeout(5, TimeUnit.SECONDS).join();
                assertThat(service.toggleStrategyEnabled(id, false)).isTrue();
                assertThat(service.toggleStrategyEnabled(id, true)).isTrue();
                return queued;
            });
            assertThat(triggerWrite).isNotNull();
            assertThat(triggerWrite.get(10, TimeUnit.SECONDS)).isTrue();

            authentication.setDetails(AuthContext.builder().tenantId(1L).userId(8L).roles(List.of("ROLE_USER")).build());
            Boolean unauthorizedToggle = transaction.execute(status -> service.toggleStrategyEnabled(id, false));
            assertThat(unauthorizedToggle).isFalse();
            StrategyConfig current = mapper.selectById(id);
            assertThat(current.getVersion()).isEqualTo(4);
            assertThat(current.getEnabled()).isTrue();
            assertThat(current.getTriggerCount()).isEqualTo(2L);
            assertThat(current.getLastTriggerTime()).isNotNull();

            assertThat(mapper.deleteById(id)).isEqualTo(1);
            assertThat(service.updateTriggerInfo(id)).isFalse();
        } finally {
            SecurityContextHolder.clearContext();
            dataSource.close();
        }
    }

    @Test
    @DisplayName("连接池参数取自 spring.datasource.druid.*，不再写死")
    void poolSettingsComeFromConfiguration() throws Exception {
        DruidConfigProperties properties = new DruidConfigProperties();
        properties.setInitialSize(2);
        properties.setMinIdle(1);
        properties.setMaxActive(7);
        properties.setMaxWait(1234L);
        properties.setTimeBetweenEvictionRunsMillis(45_000L);
        properties.setMinEvictableIdleTimeMillis(400_000L);
        properties.setTestOnBorrow(true);

        DruidDataSource dataSource = (DruidDataSource) config().mysqlDataSource(properties);
        try {
            assertThat(dataSource.getInitialSize()).isEqualTo(2);
            assertThat(dataSource.getMinIdle()).isEqualTo(1);
            assertThat(dataSource.getMaxActive()).isEqualTo(7);
            assertThat(dataSource.getMaxWait()).isEqualTo(1234L);
            assertThat(dataSource.getTimeBetweenEvictionRunsMillis()).isEqualTo(45_000L);
            assertThat(dataSource.getMinEvictableIdleTimeMillis()).isEqualTo(400_000L);
            assertThat(dataSource.isTestOnBorrow()).isTrue();
        } finally {
            dataSource.close();
        }
    }
}
