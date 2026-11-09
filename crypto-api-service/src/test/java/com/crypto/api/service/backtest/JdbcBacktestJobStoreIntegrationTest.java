package com.crypto.api.service.backtest;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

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
        String url = "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306)
                + "/crypto_analysis?useSSL=false&allowPublicKeyRetrieval=true&connectionTimeZone=UTC";
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, "root", ROOT_PASSWORD));
        jdbc.execute("CREATE USER IF NOT EXISTS 'migration_runner'@'%' IDENTIFIED BY 'job-store-ddl'");
        jdbc.execute("GRANT ALL PRIVILEGES ON crypto_analysis.* TO 'migration_runner'@'%'");
        Flyway.configure()
                .dataSource(url, "migration_runner", "job-store-ddl")
                .locations("filesystem:" + MIGRATIONS)
                .cleanDisabled(true)
                .load()
                .migrate();
        store = new JdbcBacktestJobStore(jdbc);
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
}
