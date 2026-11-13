package com.crypto.api.service.backtest;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.port.outbound.BuildIdentityProvider;
import com.crypto.api.repository.BacktestRunMapper;
import com.crypto.api.repository.BacktestRunTagMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.api.service.support.BacktestRunSchemaSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.mybatis.spring.SqlSessionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FR-13：{@link JdbcBacktestJobStore} 在真实 MySQL 上、按仓库迁移脚本建表后的条件更新语义。
 * 迁移以专用迁移账号执行（与 MysqlMigrationIntegrationTest 相同），读写以 root 连接。
 */
@Tag("integration")
@DisplayName("JdbcBacktestJobStore on MySQL（FR-13）")
class JdbcBacktestJobStoreIntegrationTest {

    private static final String ROOT_PASSWORD = "job-store-test-root-password";
    private static final Path MIGRATIONS = Path.of("..", "docker", "mysql", "migrations").toAbsolutePath().normalize();
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 4, 8, 0, 0, 123_000_000);

    private static GenericContainer<?> mysql;
    private static JdbcBacktestJobStore store;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource dataSource;
    private static BacktestRunMapper runs;
    private static BacktestRunTagMapper tags;

    @BeforeAll
    static void start() {
        mysql = new GenericContainer<>(
                "mysql:8.0.46@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b")
                .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASSWORD)
                .withEnv("MYSQL_ROOT_HOST", "%")
                .withEnv("MYSQL_DATABASE", "crypto_analysis")
                .withExposedPorts(3306)
                .withCreateContainerCmdModifier(command -> command.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(3306))))
                .waitingFor(Wait.forLogMessage(".*port: 3306  MySQL Community Server.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(3)));
        mysql.start();
        String url = "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306)
                + "/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true&connectionTimeZone=UTC";
        dataSource = new DriverManagerDataSource(url, "root", ROOT_PASSWORD);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE USER IF NOT EXISTS 'migration_runner'@'%' IDENTIFIED BY 'job-store-ddl'");
        jdbc.execute("GRANT ALL PRIVILEGES ON crypto_analysis.* TO 'migration_runner'@'%'");
        Flyway.configure()
                .dataSource(url, "migration_runner", "job-store-ddl")
                .locations("filesystem:" + MIGRATIONS)
                .cleanDisabled(true)
                .load()
                .migrate();
        store = new JdbcBacktestJobStore(jdbc);
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setCacheEnabled(false);
        configuration.addMapper(BacktestRunMapper.class);
        configuration.addMapper(BacktestRunTagMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        try {
            var session = new SqlSessionTemplate(factory.getObject());
            runs = session.getMapper(BacktestRunMapper.class);
            tags = session.getMapper(BacktestRunTagMapper.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not initialize backtest mappers", ex);
        }
    }

    @AfterAll
    static void stop() {
        if (mysql != null) {
            mysql.stop();
        }
    }

    private static BacktestJob queued(Long userId, LocalDateTime at) {
        return new BacktestJob(UUID.randomUUID().toString().replace("-", ""), 42L, userId, BacktestJob.Status.QUEUED,
                BacktestJob.Phase.QUEUED, false, "{\"symbol\":\"BTC-USDT\"}", null, null, null, "api-it", at, null,
                null, at);
    }

    @Test
    @DisplayName("插入后按原样读回，毫秒精度的 UTC 时间不偏移")
    void insertsAndReadsBack() {
        BacktestJob job = queued(7L, T0);
        store.insert(job);

        BacktestJob read = store.find(job.jobId()).orElseThrow();
        assertThat(read).isEqualTo(job);
        assertThat(store.find("00000000000000000000000000000000")).isEmpty();
    }

    @Test
    @DisplayName("状态迁移带前置条件：成功后不能再失败、取消或推进阶段")
    void transitionsAreConditional() {
        BacktestJob job = queued(11L, T0);
        store.insert(job);

        assertThat(store.markPhase(job.jobId(), BacktestJob.Phase.RUNNING_STRATEGY, T0)).as("未开始不能推进").isFalse();
        assertThat(store.markRunning(job.jobId(), T0.plusSeconds(1))).isTrue();
        assertThat(store.markRunning(job.jobId(), T0.plusSeconds(1))).as("不能重复开始").isFalse();
        assertThat(store.markPhase(job.jobId(), BacktestJob.Phase.PERSISTING, T0.plusSeconds(2))).isTrue();
        assertThat(store.markSucceeded(job.jobId(),
                new BacktestJob.RunRef("run-1", "clickhouse.kline_1m", "KLINE", null), T0.plusSeconds(3))).isTrue();

        assertThat(store.markFailed(job.jobId(), 500, "x", T0.plusSeconds(4))).isFalse();
        assertThat(store.markCancelled(job.jobId(), T0.plusSeconds(4))).isFalse();
        assertThat(store.requestCancel(job.jobId())).isFalse();
        BacktestJob done = store.find(job.jobId()).orElseThrow();
        assertThat(done.status()).isEqualTo(BacktestJob.Status.SUCCEEDED);
        assertThat(done.phase()).isEqualTo(BacktestJob.Phase.DONE);
        assertThat(done.run()).isEqualTo(new BacktestJob.RunRef("run-1", "clickhouse.kline_1m", "KLINE", null));
        assertThat(done.startedAt()).isEqualTo(T0.plusSeconds(1));
        assertThat(done.finishedAt()).isEqualTo(T0.plusSeconds(3));
    }

    @Test
    @DisplayName("排队中登记取消后不能再开始；进行中计数只算排队与执行")
    void cancelRequestBlocksStartAndCountsActive() {
        BacktestJob a = queued(21L, T0);
        BacktestJob b = queued(21L, T0);
        store.insert(a);
        store.insert(b);
        assertThat(store.countActive(42L, 21L)).isEqualTo(2);

        assertThat(store.requestCancel(a.jobId())).isTrue();
        assertThat(store.markRunning(a.jobId(), T0)).isFalse();
        assertThat(store.cancelRequested(List.of(a.jobId(), b.jobId()))).containsExactly(a.jobId());
        assertThat(store.markCancelled(a.jobId(), T0.plusSeconds(1))).isTrue();
        assertThat(store.countActive(42L, 21L)).isEqualTo(1);
        assertThat(store.countActive(42L, 22L)).isZero();
        assertThat(store.countActive(43L, 21L)).isZero();
    }

    @Test
    @DisplayName("失联判定：只失败心跳过期且不在本实例的进行中任务；失败原因截断到列宽")
    void failsOnlyStaleJobsOutsideThisInstance() {
        BacktestJob stale = queued(31L, T0);
        BacktestJob live = queued(31L, T0);
        BacktestJob fresh = queued(31L, T0.plusMinutes(5));
        store.insert(stale);
        store.insert(live);
        store.insert(fresh);
        String longMessage = "x".repeat(600);
        List<String> failed = store.failStale(T0.plusMinutes(2), Set.of(live.jobId()), 10004, longMessage,
                T0.plusMinutes(6));

        // 其他用例留下的过期行也会被判失联，这里只核对本用例的三行
        assertThat(failed).contains(stale.jobId()).doesNotContain(live.jobId(), fresh.jobId());
        BacktestJob lost = store.find(stale.jobId()).orElseThrow();
        assertThat(lost.status()).isEqualTo(BacktestJob.Status.FAILED);
        assertThat(lost.errorCode()).isEqualTo(10004);
        assertThat(lost.errorMessage()).hasSize(512);
        assertThat(store.find(live.jobId()).orElseThrow().status()).isEqualTo(BacktestJob.Status.QUEUED);
        assertThat(store.find(fresh.jobId()).orElseThrow().status()).isEqualTo(BacktestJob.Status.QUEUED);

        store.heartbeat(List.of(live.jobId()), T0.plusMinutes(7));
        assertThat(store.find(live.jobId()).orElseThrow().heartbeatAt()).isEqualTo(T0.plusMinutes(7));
    }

    @Test
    @DisplayName("job_id 唯一")
    void jobIdIsUnique() {
        BacktestJob job = queued(41L, T0);
        store.insert(job);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.insert(job))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test
    @DisplayName("迁移可重复执行：再次执行建表语句不报错、不改动已有数据")
    void migrationIsRepeatable() throws Exception {
        BacktestJob job = queued(51L, T0);
        store.insert(job);
        String sql = java.nio.file.Files.readString(MIGRATIONS.resolve("V20261104__backtest_jobs.sql"));
        for (String statement : sql.split(";")) {
            String trimmed = statement.lines().filter(line -> !line.startsWith("--")).reduce("", (x, y) -> x + "\n" + y).trim();
            if (!trimmed.isEmpty()) {
                jdbc.execute(trimmed);
            }
        }
        assertThat(store.find(job.jobId())).contains(job);
    }

    @Test
    void cancellationAndPersistenceHaveOneDurableWinner() {
        BacktestJob cancelled = queued(7L, T0);
        store.insert(cancelled);
        assertThat(store.markRunning(cancelled.jobId(), T0)).isTrue();
        assertThat(store.requestCancel(cancelled.jobId())).isTrue();
        assertThat(store.markPhase(cancelled.jobId(), BacktestJob.Phase.PERSISTING, T0)).isFalse();
        assertThat(store.markSucceeded(cancelled.jobId(), new BacktestJob.RunRef("never", null, null, null), T0))
                .isFalse();
        assertThat(store.markCancelled(cancelled.jobId(), T0)).isTrue();

        BacktestJob saving = readyToCommit();
        assertThat(store.requestCancel(saving.jobId())).isTrue();
        assertThat(store.markCancelled(saving.jobId(), T0)).as("旧排队快照不能覆盖已保存阶段").isFalse();
        assertThat(store.markPhase(saving.jobId(), BacktestJob.Phase.RUNNING_STRATEGY, T0)).isFalse();
        assertThat(store.markSucceeded(saving.jobId(), new BacktestJob.RunRef("stored", null, null, null), T0))
                .isTrue();
    }

    @Test
    void tagFailureRollsBackTheWholeCommitAndRetryDoesNotDuplicateTheRun() throws Exception {
        BacktestJob job = readyToCommit();
        String runId = UUID.randomUUID().toString().replace("-", "");
        String trigger = "backtest_reject_" + runId;
        var persistence = persistence(tags);
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE INSERT ON backtest_run_tags FOR EACH ROW "
                + "BEGIN IF NEW.run_id = '" + runId + "' AND NEW.tag_key = 'params_hash' THEN "
                + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'injected manifest failure'; END IF; END");
        login();
        try {
            assertThatThrownBy(() -> persistence.persistJobRun(job.jobId(), runId, params(), result(), meta()))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(count("backtest_runs", runId)).isZero();
            assertThat(count("backtest_run_tags", runId)).isZero();
            BacktestJob rolledBack = store.find(job.jobId()).orElseThrow();
            assertThat(rolledBack.status()).isEqualTo(BacktestJob.Status.RUNNING);
            assertThat(rolledBack.phase()).isEqualTo(BacktestJob.Phase.PERSISTING);
            assertThat(rolledBack.run()).isNull();
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
            SecurityContextHolder.clearContext();
        }

        login();
        try {
            persistence.persistJobRun(job.jobId(), runId, params(), result(), meta());
            BacktestJob restored = new JdbcBacktestJobStore(jdbc).find(job.jobId()).orElseThrow();
            assertThat(restored.status()).isEqualTo(BacktestJob.Status.SUCCEEDED);
            assertThat(restored.run()).isEqualTo(new BacktestJob.RunRef(runId, "KLINE", "BAR", meta().dataVersion));
            assertThat(count("backtest_runs", runId)).isEqualTo(1);
            Map<String, String> manifest = persistence.loadRunTags(runId);
            assertThat(manifest).containsEntry("data_version", meta().dataVersion)
                    .containsEntry("code_version", "integration-build").containsKey("params_hash");
            assertThat(count("backtest_run_tags", runId)).isEqualTo(manifest.size());

            String secondRun = UUID.randomUUID().toString().replace("-", "");
            assertThatThrownBy(() -> persistence.persistJobRun(job.jobId(), secondRun, params(), result(), meta()))
                    .isInstanceOf(CancellationException.class);
            assertThat(count("backtest_runs", secondRun)).isZero();
            assertThat(count("backtest_run_tags", secondRun)).isZero();
            // 新建读侧且无内存结果缓存，模拟提交后进程退出；失联清理不能改写成功任务。
            var restarted = persistence(tags);
            assertThat(restarted.loadPersistedResult(runId).getFinalCapital()).isEqualTo(10100);
            assertThat(restarted.loadAccessibleSuccessfulSource(runId).dataVersion()).isEqualTo(meta().dataVersion);
            LocalDateTime later = com.crypto.common.utils.DateTimeUtil.nowUtc().plusDays(1);
            assertThat(store.failStale(later, Set.of(), 500, "lost", later))
                    .doesNotContain(job.jobId());
            assertThat(store.find(job.jobId()).orElseThrow().runId()).isEqualTo(runId);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void uncommittedSuccessRunAndTagsAreInvisibleUntilTheSameTransactionCompletes() throws Exception {
        BacktestJob job = readyToCommit();
        String runId = UUID.randomUUID().toString().replace("-", "");
        CountDownLatch inserting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var blocking = mock(BacktestRunTagMapper.class);
        when(blocking.insert(org.mockito.ArgumentMatchers.any(com.crypto.api.entity.BacktestRunTag.class)))
                .thenAnswer(invocation -> {
                    com.crypto.api.entity.BacktestRunTag tag = invocation.getArgument(0);
                    if ("params_hash".equals(tag.getTagKey())) {
                        inserting.countDown();
                        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                    }
                    return tags.insert(tag);
                });
        var persistence = persistence(blocking);
        try (var workers = Executors.newSingleThreadExecutor()) {
            var commit = workers.submit(() -> {
                login();
                try {
                    persistence.persistJobRun(job.jobId(), runId, params(), result(), meta());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            try {
                assertThat(inserting.await(10, TimeUnit.SECONDS)).isTrue();
                BacktestJob visible = store.find(job.jobId()).orElseThrow();
                assertThat(visible.status()).isEqualTo(BacktestJob.Status.RUNNING);
                assertThat(visible.runId()).isNull();
                assertThat(count("backtest_runs", runId)).isZero();
                assertThat(count("backtest_run_tags", runId)).isZero();
            } finally {
                release.countDown();
            }
            commit.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertThat(store.find(job.jobId()).orElseThrow().status()).isEqualTo(BacktestJob.Status.SUCCEEDED);
        assertThat(count("backtest_runs", runId)).isEqualTo(1);
        assertThat(count("backtest_run_tags", runId)).isGreaterThan(0);
    }

    @Test
    void missingResultColumnFailsWithoutChangingTheSchemaOrSavingASummaryOnlyRun() {
        String runId = UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("ALTER TABLE backtest_runs DROP COLUMN result_json");
        login();
        try {
            assertThatThrownBy(() -> persistence(tags).persistRun(runId, params(), result(), meta()))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("migrations");
            assertThat(new BacktestRunSchemaSupport(jdbc).isResultJsonColumnAvailable()).isFalse();
            assertThat(count("backtest_runs", runId)).isZero();
            assertThat(count("backtest_run_tags", runId)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE backtest_runs ADD COLUMN result_json MEDIUMTEXT NULL");
            SecurityContextHolder.clearContext();
        }
    }

    private static BacktestJob readyToCommit() {
        BacktestJob job = queued(7L, T0);
        store.insert(job);
        assertThat(store.markRunning(job.jobId(), T0)).isTrue();
        assertThat(store.markPhase(job.jobId(), BacktestJob.Phase.PERSISTING, T0)).isTrue();
        return job;
    }

    private static BacktestRunPersistenceService persistence(BacktestRunTagMapper tagMapper) {
        var build = mock(BuildIdentityProvider.class);
        when(build.getCodeVersion()).thenReturn("integration-build");
        when(build.getBuildTime()).thenReturn("2026-11-13");
        var target = new BacktestRunPersistenceService(runs, tagMapper, build,
                new ObjectMapper().findAndRegisterModules(), new BacktestRunSchemaSupport(jdbc), store);
        var transaction = new TransactionInterceptor();
        transaction.setTransactionManager(new DataSourceTransactionManager(dataSource));
        transaction.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        transaction.afterPropertiesSet();
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(transaction);
        return (BacktestRunPersistenceService) factory.getProxy();
    }

    private static BacktestParams params() {
        return BacktestParams.builder().symbol("BTC-USDT").interval("1m").engineMode("BAR").dataSource("KLINE")
                .strategyType("MACD").startTime(1_700_000_000_000L).endTime(1_700_000_180_000L)
                .initialCash(new BigDecimal("10000")).build();
    }

    private static BacktestResult result() {
        return BacktestResult.builder().finalCapital(10100).totalReturn(1).maxDrawdown(0).sharpeRatio(0).build();
    }

    private static BacktestDataMeta meta() {
        var meta = new BacktestDataMeta();
        meta.dataVersion = "bars-v1-sha256:" + "a".repeat(64);
        meta.engineMode = "BAR";
        meta.dataSource = "KLINE";
        meta.interval = "1m";
        meta.dataCount = 3;
        meta.dataStart = T0;
        meta.dataEnd = T0.plusMinutes(3);
        return meta;
    }

    private static int count(String table, String runId) {
        // 表名仅来自上述两个测试表常量；运行 ID 始终作为绑定参数。
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE run_id = ?", Integer.class, runId);
    }

    private static void login() {
        var auth = new AuthContext();
        auth.setTenantId(42L);
        auth.setUserId(7L);
        auth.setRoles(List.of("ROLE_USER"));
        var token = new UsernamePasswordAuthenticationToken("integration-user", null, List.of());
        token.setDetails(auth);
        SecurityContextHolder.setContext(new SecurityContextImpl(token));
    }
}
