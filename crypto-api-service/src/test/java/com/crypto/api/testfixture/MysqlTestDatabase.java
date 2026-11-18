package com.crypto.api.testfixture;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.flywaydb.core.Flyway;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.nio.file.Path;
import java.time.Duration;

/** 交易持久化的隔离数据库：真实迁移、MyBatis 与同源的生产事务代理。 */
@SuppressWarnings("resource")
public final class MysqlTestDatabase implements AutoCloseable {
    private static final String TEST_ROOT_PASSWORD = "execution-test-root-password";
    private final GenericContainer<?> container;
    private DriverManagerDataSource dataSource;

    private MysqlTestDatabase() {
        container = new GenericContainer<>(
                "mysql:8.0.46@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b")
                .withEnv("MYSQL_ROOT_PASSWORD", TEST_ROOT_PASSWORD)
                .withEnv("MYSQL_ROOT_HOST", "%")
                .withEnv("MYSQL_DATABASE", "crypto_analysis")
                .withExposedPorts(3306)
                .withCreateContainerCmdModifier(command -> command.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(3306))))
                .waitingFor(Wait.forLogMessage(".*port: 3306  MySQL Community Server.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(3)));
    }

    public static MysqlTestDatabase start() {
        var database = new MysqlTestDatabase();
        try {
            database.container.start();
            String url = "jdbc:mysql://" + database.container.getHost() + ":" + database.container.getMappedPort(3306)
                    + "/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true&connectionTimeZone=UTC";
            database.dataSource = new DriverManagerDataSource(url, "root", TEST_ROOT_PASSWORD);
            database.jdbc().execute("CREATE USER IF NOT EXISTS 'migration_runner'@'%' IDENTIFIED BY 'execution-test-ddl'");
            database.jdbc().execute("GRANT ALL PRIVILEGES ON crypto_analysis.* TO 'migration_runner'@'%'");
            Flyway.configure().dataSource(url, "migration_runner", "execution-test-ddl")
                    .locations("filesystem:" + Path.of("..", "docker", "mysql", "migrations").toAbsolutePath().normalize())
                    .cleanDisabled(true).load().migrate();
            return database;
        } catch (RuntimeException | Error failed) {
            try {
                database.close();
            } catch (RuntimeException cleanup) {
                failed.addSuppressed(cleanup);
            }
            throw failed;
        }
    }

    public JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource);
    }

    public SqlSessionTemplate mappers(Class<?>... mapperTypes) {
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setCacheEnabled(false);
        for (Class<?> type : mapperTypes) configuration.addMapper(type);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        try {
            return new SqlSessionTemplate(factory.getObject());
        } catch (Exception failed) {
            throw new IllegalStateException("Could not initialize execution mappers", failed);
        }
    }

    public <T> T transactional(Class<T> type, T target) {
        var transaction = new TransactionInterceptor();
        transaction.setTransactionManager(new DataSourceTransactionManager(dataSource));
        transaction.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        transaction.afterPropertiesSet();
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(transaction);
        return type.cast(factory.getProxy());
    }

    @Override
    public void close() {
        container.stop();
    }
}
