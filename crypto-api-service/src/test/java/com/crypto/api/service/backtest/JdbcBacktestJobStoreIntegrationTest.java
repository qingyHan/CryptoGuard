package com.crypto.api.service.backtest;

import com.crypto.api.config.BacktestJobProperties;
import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.controller.AnalysisAdvancedController;
import com.crypto.api.controller.BacktestJobController;
import com.crypto.api.controller.BacktestRunController;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.port.outbound.BuildIdentityProvider;
import com.crypto.api.repository.BacktestRunMapper;
import com.crypto.api.repository.BacktestRunTagMapper;
import com.crypto.api.repository.PaperTradingPositionMapper;
import com.crypto.api.repository.PaperTradingTradeMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.api.service.support.BacktestRunSchemaSupport;
import com.crypto.api.service.support.PaperTradingFeedService;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.api.testfixture.MysqlTestDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.math.BigDecimal;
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
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FR-13：{@link JdbcBacktestJobStore} 在真实 MySQL 上、按仓库迁移脚本建表后的条件更新语义。
 * 迁移以专用迁移账号执行（与 MysqlMigrationIntegrationTest 相同），读写以 root 连接。
 */
@Tag("integration")
@DisplayName("JdbcBacktestJobStore on MySQL（FR-13）")
class JdbcBacktestJobStoreIntegrationTest {

    private static final Path MIGRATIONS = Path.of("..", "docker", "mysql", "migrations").toAbsolutePath().normalize();
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 4, 8, 0, 0, 123_000_000);

    private static MysqlTestDatabase database;
    private static JdbcBacktestJobStore store;
    private static JdbcTemplate jdbc;
    private static BacktestRunMapper runs;
    private static BacktestRunTagMapper tags;

    @BeforeAll
    static void start() {
        database = MysqlTestDatabase.start();
        jdbc = database.jdbc();
        store = new JdbcBacktestJobStore(jdbc);
        var session = database.mappers(BacktestRunMapper.class, BacktestRunTagMapper.class);
        runs = session.getMapper(BacktestRunMapper.class);
        tags = session.getMapper(BacktestRunTagMapper.class);
    }

    @AfterAll
    static void stop() {
        if (database != null) {
            database.close();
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

    @ParameterizedTest
    @CsvSource({"FUTURE_VALUE, QUEUED", "QUEUED, FUTURE_VALUE"})
    @DisplayName("未知的持久化状态或阶段对属主返回通用 500，对无权限调用者返回 404")
    void invalidPersistedJobStateReturnsInternalServerError(String storedStatus, String storedPhase) throws Exception {
        BacktestJob job = queued(7L, T0);
        store.insert(job);
        jdbc.update("UPDATE backtest_jobs SET status = ?, phase = ? WHERE job_id = ?",
                storedStatus, storedPhase, job.jobId());
        var service = new BacktestJobService(store, mock(BacktestRunExecutor.class), new BacktestJobProperties(),
                new ObjectMapper());

        login();
        try {
            var mvc = mvc(new BacktestJobController(service));
            mvc.perform(get("/api/backtests/jobs/{jobId}", job.jobId()))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value(500))
                    .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试"))
                    .andExpect(result -> assertThat(result.getResolvedException())
                            .isInstanceOf(DataRetrievalFailureException.class)
                            .hasMessageNotContaining("FUTURE_VALUE")
                            .hasNoCause());
            login(42L, 8L, "ROLE_USER");
            assertJobHidden(mvc, job.jobId());
            login(43L, 7L, "ROLE_ADMIN");
            assertJobHidden(mvc, job.jobId());
            assertThat(jdbc.queryForObject("SELECT cancel_requested FROM backtest_jobs WHERE job_id = ?",
                    Boolean.class, job.jobId())).isFalse();
        } finally {
            SecurityContextHolder.clearContext();
            service.shutdown();
            jdbc.update("DELETE FROM backtest_jobs WHERE job_id = ?", job.jobId());
        }
    }

    @ParameterizedTest
    @CsvSource({"42, 7, ROLE_USER, true", "42, 9, ROLE_ADMIN, true",
            "42, 8, ROLE_USER, false", "43, 7, ROLE_ADMIN, false"})
    @DisplayName("持久化任务的查询与取消仅允许属主及同租户管理员")
    void persistedJobsAreScopedOnReadAndCancel(long tenantId, long userId, String role, boolean allowed)
            throws Exception {
        BacktestJob job = queued(7L, T0);
        var service = new BacktestJobService(store, mock(BacktestRunExecutor.class), new BacktestJobProperties(),
                new ObjectMapper());
        try {
            store.insert(job);
            var mvc = mvc(new BacktestJobController(service));
            login(tenantId, userId, role);
            if (allowed) {
                mvc.perform(get("/api/backtests/jobs/{jobId}", job.jobId()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.status").value("QUEUED"));
                mvc.perform(delete("/api/backtests/jobs/{jobId}", job.jobId()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.status").value("CANCELLED"));
                BacktestJob cancelled = store.find(job.jobId()).orElseThrow();
                assertThat(cancelled.status()).isEqualTo(BacktestJob.Status.CANCELLED);
                assertThat(cancelled.cancelRequested()).isTrue();
            } else {
                assertJobHidden(mvc, job.jobId());
                assertThat(store.find(job.jobId())).contains(job);
            }
        } finally {
            SecurityContextHolder.clearContext();
            service.shutdown();
            jdbc.update("DELETE FROM backtest_jobs WHERE job_id = ?", job.jobId());
        }
    }

    @Test
    @DisplayName("已有缓存的持久化回测运行及近期列表均受租户和属主约束")
    void persistedRunsAreScopedWithWarmCacheAndInRecentList() throws Exception {
        String runId = UUID.randomUUID().toString().replace("-", "");
        var persistence = persistence(tags);
        var cache = new BacktestRunStore();
        var session = database.mappers(PaperTradingPositionMapper.class, PaperTradingTradeMapper.class);
        var papers = new PaperTradingPersistenceService(session.getMapper(PaperTradingPositionMapper.class),
                session.getMapper(PaperTradingTradeMapper.class), new ObjectMapper());
        var paperTrading = new PaperTradingService(papers, mock(PaperTradingFeedService.class), persistence);
        String conversion = "/api/backtests/runs/" + runId + "/paper-trading-account";
        var metrics = new SimpleMeterRegistry();
        try {
            var run = new BacktestRunController(null, cache, persistence, paperTrading, metrics);
            var analysis = new AnalysisAdvancedController(null, cache, persistence, null, null, null,
                    new ModelProperties(), null);
            var mvc = mvc(run, analysis);

            login();
            persistence.persistRun(runId, params(), result(), meta());
            assertThat(cache.get(runId)).isNull();
            assertRunVisible(mvc, runId);
            assertThat(cache.get(runId)).isNotNull();
            assertThat(persistence.loadAccessibleSuccessfulSource(runId).dataVersion()).isEqualTo(meta().dataVersion);
            mvc.perform(post(conversion)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.sourceBacktestRunId").value(runId));
            mvc.perform(post(conversion)).andExpect(status().isOk());

            login(42L, 9L, "ROLE_ADMIN");
            assertRunVisible(mvc, runId);
            assertThat(persistence.loadAccessibleSuccessfulSource(runId)).isNotNull();
            mvc.perform(post(conversion)).andExpect(status().isOk());

            login(42L, 8L, "ROLE_USER");
            assertRunHidden(mvc, runId);
            assertThat(persistence.loadAccessibleSuccessfulSource(runId)).isNull();
            mvc.perform(post(conversion)).andExpect(status().isNotFound());

            login(43L, 7L, "ROLE_ADMIN");
            assertRunHidden(mvc, runId);
            assertThat(persistence.loadAccessibleSuccessfulSource(runId)).isNull();
            mvc.perform(post(conversion)).andExpect(status().isNotFound());
            assertThat(jdbc.queryForList("""
                    SELECT user_id FROM paper_trading_position
                    WHERE tenant_id = 42 AND source_backtest_run_id = ?
                    """, Long.class, runId)).containsExactlyInAnyOrder(7L, 9L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_trading_position WHERE source_backtest_run_id = ?",
                    Long.class, runId)).isEqualTo(2L);
        } finally {
            metrics.close();
            SecurityContextHolder.clearContext();
            jdbc.update("DELETE FROM paper_trading_position WHERE source_backtest_run_id = ?", runId);
            jdbc.update("DELETE FROM backtest_run_tags WHERE run_id = ?", runId);
            jdbc.update("DELETE FROM backtest_runs WHERE run_id = ?", runId);
        }
    }

    private static MockMvc mvc(Object... controllers) {
        return MockMvcBuilders.standaloneSetup(controllers).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static void assertJobHidden(MockMvc mvc, String jobId) throws Exception {
        mvc.perform(get("/api/backtests/jobs/{jobId}", jobId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40007));
        mvc.perform(delete("/api/backtests/jobs/{jobId}", jobId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40007));
    }

    private static void assertRunVisible(MockMvc mvc, String runId) throws Exception {
        mvc.perform(get("/api/backtests/runs/{runId}", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.finalCapital").value(10100));
        mvc.perform(get("/api/backtests/runs/{runId}/trades", runId)).andExpect(status().isOk());
        mvc.perform(get("/api/backtests/runs/{runId}/equity", runId)).andExpect(status().isOk());
        mvc.perform(get("/api/backtests/runs/{runId}/tags", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tags.code_version").value("integration-build"));
        mvc.perform(get("/api/analysis/attribution/{runId}", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runId").value(runId));
        mvc.perform(get("/api/analysis/backtest/runs/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].runId").value(hasItem(runId)));
    }

    private static void assertRunHidden(MockMvc mvc, String runId) throws Exception {
        for (String suffix : List.of("", "/trades", "/equity", "/tags")) {
            mvc.perform(get("/api/backtests/runs/{runId}" + suffix, runId)).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/analysis/attribution/{runId}", runId)).andExpect(status().isNotFound());
        mvc.perform(get("/api/analysis/backtest/runs/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].runId").value(not(hasItem(runId))));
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
        return database.transactional(BacktestRunPersistenceService.class, target);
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
        login(42L, 7L, "ROLE_USER");
    }

    private static void login(long tenantId, long userId, String role) {
        var auth = new AuthContext();
        auth.setTenantId(tenantId);
        auth.setUserId(userId);
        auth.setRoles(List.of(role));
        var token = new UsernamePasswordAuthenticationToken("integration-user", null, List.of());
        token.setDetails(auth);
        SecurityContextHolder.setContext(new SecurityContextImpl(token));
    }
}
