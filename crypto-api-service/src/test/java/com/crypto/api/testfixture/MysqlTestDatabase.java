package com.crypto.api.testfixture;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;

/** 交易持久化的隔离数据库：真实初始化、MyBatis 与同源的生产事务代理。 */
@SuppressWarnings("resource")
public final class MysqlTestDatabase implements AutoCloseable {
    private static final String TEST_ROOT_PASSWORD = "execution-test-root-password";
    private static final String TEST_APP_PASSWORD = "execution-test-app-password";
    private static final Path MYSQL_FILES = Path.of("..", "docker", "mysql").toAbsolutePath();
    private static final Path SCHEMA = MYSQL_FILES.resolve("init/schema.sql");
    private final GenericContainer<?> container;
    private DriverManagerDataSource dataSource;

    private MysqlTestDatabase() {
        container = withSchema(new GenericContainer<>(
                "mysql:8.0.46@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b")
                .withEnv("MYSQL_ROOT_PASSWORD", TEST_ROOT_PASSWORD)
                .withEnv("MYSQL_ROOT_HOST", "%")
                .withEnv("MYSQL_DATABASE", "crypto_analysis"))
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

    public static GenericContainer<?> withSchema(GenericContainer<?> mysql) {
        return mysql.withEnv("MYSQL_APP_PASSWORD", TEST_APP_PASSWORD)
                .withEnv("MYSQL_MIGRATION_USER", "crypto_migrator")
                .withEnv("MYSQL_MIGRATION_PASSWORD", "execution-test-schema-password")
                .withCopyFileToContainer(MountableFile.forHostPath(MYSQL_FILES.resolve("init-schema.sh")),
                        "/docker-entrypoint-initdb.d/20-cryptoguard.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(SCHEMA), "/opt/cryptoguard/schema.sql")
                .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci");
    }

    public JdbcTemplate applicationJdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(
                Objects.requireNonNull(dataSource.getUrl()), "crypto_app", TEST_APP_PASSWORD));
    }

    // Opt-in fixtures for an already isolated server share the same initialization SQL.
    public static void initializeSchema(DataSource dataSource) throws IOException, SQLException {
        var jdbc = new JdbcTemplate(dataSource);
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.VIEWS
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='v_unread_alerts_summary'
                )
                """, Boolean.class))) {
            return;
        }
        String[] parts = Files.readString(SCHEMA).split("(?m)^DELIMITER (?://|;)\\h*$");
        if (parts.length != 3) {
            throw new IllegalStateException("Expected one MySQL routine delimiter block");
        }
        try (var connection = dataSource.getConnection()) {
            new ResourceDatabasePopulator(sqlResource(parts[0])).populate(connection);
            var routines = new ResourceDatabasePopulator(sqlResource(parts[1]));
            routines.setSeparator("//");
            routines.populate(connection);
            new ResourceDatabasePopulator(sqlResource(parts[2])).populate(connection);
        }
    }

    private static ByteArrayResource sqlResource(String sql) {
        return new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8));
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
