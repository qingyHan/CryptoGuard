package com.crypto.api.service.backtest;

import com.crypto.api.config.BacktestJobProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("BacktestJobService（FR-13）")
class BacktestJobServiceTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 4, 8, 0);

    private final InMemoryBacktestJobStore store = new InMemoryBacktestJobStore();
    private final BacktestRunExecutor executor = mock(BacktestRunExecutor.class);
    private final BacktestJobProperties properties = new BacktestJobProperties();
    private final AtomicReference<LocalDateTime> now = new AtomicReference<>(T0);
    private ExecutorService pool;

    @BeforeEach
    void setUp() {
        login(7L, 42L, "ROLE_USER");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    private BacktestJobService service(ExecutorService executorService) {
        return service(executorService, store);
    }

    private BacktestJobService service(ExecutorService executorService, BacktestJobStore jobStore) {
        pool = executorService;
        return new BacktestJobService(jobStore, executor, properties, new ObjectMapper(), executorService, now::get,
                "api-test");
    }

    private BacktestJobService service() {
        return service(new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()));
    }

    /** 计算出口替身模拟执行器的提交契约；真实运行、标签及状态的联合事务由 MySQL 集成测试验证。 */
    private Map<String, Object> complete(String jobId, Map<String, Object> result) {
        BacktestJob job = store.find(jobId).orElseThrow();
        if (job.phase() != BacktestJob.Phase.PERSISTING) {
            assertThat(store.markPhase(jobId, BacktestJob.Phase.PERSISTING, now.get())).isTrue();
        }
        assertThat(store.markSucceeded(jobId, new BacktestJob.RunRef((String) result.get("runId"),
                (String) result.get("dataSource"), (String) result.get("engineMode"),
                (String) result.get("dataVersion")), now.get())).isTrue();
        return result;
    }

    private static BacktestParams params() {
        return BacktestParams.builder().symbol("BTC-USDT").strategyType("MACD").interval("1m")
                .startTime(0L).endTime(60_000L).initialCash(new BigDecimal("10000")).build();
    }

    private BacktestJob await(String jobId, BacktestJob.Status status) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            BacktestJob job = store.find(jobId).orElseThrow();
            if (job.status() == status) {
                return job;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("job " + jobId + " did not reach " + status + ": " + store.find(jobId));
    }

    @Test
    @DisplayName("提交即返回排队中的任务；执行线程沿用提交者身份，按阶段推进后成功并记下 runId")
    void submittedJobRunsAsTheSubmitterAndSucceeds() throws Exception {
        AtomicReference<Long> workerUser = new AtomicReference<>();
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            workerUser.set(CurrentUserContext.userIdOrNull());
            BacktestRunExecutor.Progress progress = invocation.getArgument(1);
            progress.enter(BacktestJob.Phase.LOADING_DATA);
            progress.enter(BacktestJob.Phase.RUNNING_STRATEGY);
            progress.enter(BacktestJob.Phase.PERSISTING);
            return complete(invocation.getArgument(2),
                    Map.of("runId", "run-1", "dataSource", "KLINE", "engineMode", "BAR"));
        });

        BacktestJob submitted = service().submit(params());

        assertThat(submitted.status()).isEqualTo(BacktestJob.Status.QUEUED);
        assertThat(submitted.tenantId()).isEqualTo(42L);
        assertThat(submitted.userId()).isEqualTo(7L);
        BacktestJob done = await(submitted.jobId(), BacktestJob.Status.SUCCEEDED);
        assertThat(done.run()).as("数据来源随运行记下；后端没给的数据版本为 null")
                .isEqualTo(new BacktestJob.RunRef("run-1", "KLINE", "BAR", null));
        assertThat(done.phase()).isEqualTo(BacktestJob.Phase.DONE);
        assertThat(done.startedAt()).isEqualTo(T0);
        assertThat(done.finishedAt()).isEqualTo(T0);
        assertThat(done.errorCode()).isNull();
        assertThat(workerUser.get()).as("运行记录须归属提交者").isEqualTo(7L);
    }

    @Test
    @DisplayName("参数有误在提交时就 400，不入库、不排队")
    void invalidParamsAreRejectedAtSubmit() {
        doThrow(new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid time range"))
                .when(executor).validate(any());

        assertThatThrownBy(() -> service().submit(params()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getHttpStatus().value()).isEqualTo(400);
        assertThat(store.countActive(42L, 7L)).isZero();
    }

    @Test
    @DisplayName("用户进行中的任务达到上限时 429，不入库")
    void perUserLimitIsEnforced() throws Exception {
        properties.setMaxActivePerUser(1);
        CountDownLatch release = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            release.await();
            return complete(invocation.getArgument(2), Map.of("runId", "run-1"));
        });
        BacktestJobService service = service();
        service.submit(params());

        assertThatThrownBy(() -> service.submit(params()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    assertThat(((BusinessException) ex).getBizCode()).isEqualTo(BizCode.BACKTEST_JOB_LIMIT.getCode());
                    assertThat(((BusinessException) ex).getHttpStatus().value()).isEqualTo(429);
                });
        assertThat(store.countActive(42L, 7L)).isEqualTo(1);
        // 另一个用户不受影响
        login(8L, 42L, "ROLE_USER");
        properties.setMaxActivePerUser(1);
        assertThat(store.countActive(42L, 8L)).isZero();
        release.countDown();
    }

    @Test
    @DisplayName("本实例队列已满时 503，已入库的行标为失败而不是永远排队")
    void fullQueueIsRejectedAndRecorded() throws Exception {
        properties.setMaxActivePerUser(5);
        CountDownLatch release = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            release.await();
            return complete(invocation.getArgument(2), Map.of("runId", "run-1"));
        });
        BacktestJobService service = service(new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>()));
        BacktestJob first = service.submit(params());
        await(first.jobId(), BacktestJob.Status.RUNNING);

        assertThatThrownBy(() -> service.submit(params()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getHttpStatus().value()).isEqualTo(503);
        assertThat(store.countActive(42L, 7L)).as("被拒的任务不占用户名额").isEqualTo(1);
        release.countDown();
        await(first.jobId(), BacktestJob.Status.SUCCEEDED);
    }

    @Test
    @DisplayName("业务拒绝（如数据量超限）记下业务码与原因")
    void businessFailureKeepsItsReason() throws Exception {
        when(executor.executeJob(any(), any(), any())).thenThrow(new BusinessException(BizCode.BACKTEST_DATA_TOO_LARGE,
                "kline rows 200000 exceed limit 100000"));

        BacktestJob job = service().submit(params());

        BacktestJob failed = await(job.jobId(), BacktestJob.Status.FAILED);
        assertThat(failed.errorCode()).isEqualTo(BizCode.BACKTEST_DATA_TOO_LARGE.getCode());
        assertThat(failed.errorMessage()).isEqualTo("kline rows 200000 exceed limit 100000");
    }

    @Test
    @DisplayName("参数类拒绝（如 K 线不足预热）与同步接口一样按 400 类业务原因记下，不当作内部错误")
    void argumentRejectionKeepsItsReason() throws Exception {
        when(executor.executeJob(any(), any(), any())).thenThrow(new IllegalArgumentException(
                "Insufficient data for MACD Cross Strategy backtest (need >= 34 bars, got 1)"));

        BacktestJob job = service().submit(params());

        BacktestJob failed = await(job.jobId(), BacktestJob.Status.FAILED);
        assertThat(failed.errorCode()).isEqualTo(BizCode.BACKTEST_PARAM_INVALID.getCode());
        assertThat(failed.errorMessage())
                .isEqualTo("Insufficient data for MACD Cross Strategy backtest (need >= 34 bars, got 1)");
    }

    @Test
    @DisplayName("内部错误只记通用说明，不把异常细节写进对外可见的任务")
    void internalFailureDoesNotLeakDetails() throws Exception {
        when(executor.executeJob(any(), any(), any())).thenThrow(new IllegalStateException("jdbc:clickhouse://secret-host"));

        BacktestJob job = service().submit(params());

        BacktestJob failed = await(job.jobId(), BacktestJob.Status.FAILED);
        assertThat(failed.errorCode()).isEqualTo(500);
        assertThat(failed.errorMessage()).isEqualTo(BacktestJobService.INTERNAL_MESSAGE).doesNotContain("secret");
    }

    @Test
    @DisplayName("取消执行中的任务：中断执行线程，任务结束为已取消，不记 runId")
    void cancellingARunningJobInterruptsIt() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException interrupted) {
                // 底层调用常以自己的异常结束并保留中断标记
                Thread.currentThread().interrupt();
                throw new IllegalStateException("query interrupted");
            }
            return complete(invocation.getArgument(2), Map.of("runId", "never"));
        });
        BacktestJobService service = service();
        BacktestJob job = service.submit(params());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        BacktestJob answered = service.cancel(job.jobId());

        assertThat(answered.cancelRequested()).isTrue();
        BacktestJob cancelled = await(job.jobId(), BacktestJob.Status.CANCELLED);
        assertThat(cancelled.runId()).isNull();
        assertThat(cancelled.errorCode()).isNull();
    }

    @Test
    @DisplayName("已开始保存结果时取消为时已晚：不中断保存，任务照常成功并指向已入库的运行")
    void cancellingWhilePersistingIsTooLate() throws Exception {
        CountDownLatch persisting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            BacktestRunExecutor.Progress progress = invocation.getArgument(1);
            progress.enter(BacktestJob.Phase.PERSISTING);
            persisting.countDown();
            release.await();
            return complete(invocation.getArgument(2), Map.of("runId", "run-stored"));
        });
        BacktestJobService service = service();
        BacktestJob job = service.submit(params());
        assertThat(persisting.await(5, TimeUnit.SECONDS)).isTrue();

        BacktestJob answered = service.cancel(job.jobId());
        release.countDown();

        assertThat(answered.cancelRequested()).isTrue();
        assertThat(answered.phase()).isEqualTo(BacktestJob.Phase.PERSISTING);
        BacktestJob done = await(job.jobId(), BacktestJob.Status.SUCCEEDED);
        assertThat(done.runId()).isEqualTo("run-stored");
    }

    @Test
    void interruptedPersistenceFailureEndsAsFailedInsteadOfLeavingAnActiveJob() throws Exception {
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            BacktestRunExecutor.Progress progress = invocation.getArgument(1);
            progress.enter(BacktestJob.Phase.PERSISTING);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("persistence interrupted before commit");
        });

        BacktestJob submitted = service().submit(params());

        BacktestJob failed = await(submitted.jobId(), BacktestJob.Status.FAILED);
        assertThat(failed.runId()).isNull();
        assertThat(failed.errorCode()).isEqualTo(500);
    }

    @Test
    void cancellationWithAQueuedSnapshotCannotOverwriteAWorkerThatHasEnteredPersistence() throws Exception {
        CountDownLatch startWorker = new CountDownLatch(1);
        CountDownLatch persisting = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        var single = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>());
        BacktestJobStore racingStore = mock(BacktestJobStore.class, org.mockito.AdditionalAnswers.delegatesTo(store));
        BacktestJobService service = service(single, racingStore);
        single.submit(() -> {
            try {
                startWorker.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            BacktestRunExecutor.Progress progress = invocation.getArgument(1);
            progress.enter(BacktestJob.Phase.PERSISTING);
            persisting.countDown();
            assertThat(commit.await(5, TimeUnit.SECONDS)).isTrue();
            return complete(invocation.getArgument(2), Map.of("runId", "run-after-old-snapshot"));
        });
        BacktestJob submitted = service.submit(params());
        AtomicBoolean firstRead = new AtomicBoolean(true);
        Thread canceller = Thread.currentThread();
        doAnswer(invocation -> {
            var snapshot = store.findAccessible(submitted.jobId(), 42L, 7L, false);
            if (Thread.currentThread() == canceller && firstRead.getAndSet(false)) {
                startWorker.countDown();
                assertThat(persisting.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return snapshot;
        }).when(racingStore).findAccessible(submitted.jobId(), 42L, 7L, false);

        try {
            BacktestJob answered = service.cancel(submitted.jobId());

            assertThat(answered.status()).isEqualTo(BacktestJob.Status.RUNNING);
            assertThat(answered.phase()).isEqualTo(BacktestJob.Phase.PERSISTING);
            assertThat(answered.cancelRequested()).isTrue();
        } finally {
            startWorker.countDown();
            commit.countDown();
        }
        assertThat(await(submitted.jobId(), BacktestJob.Status.SUCCEEDED).runId())
                .isEqualTo("run-after-old-snapshot");
    }

    @Test
    @DisplayName("取消排队中的任务：立即结束，之后也不会执行")
    void cancellingAQueuedJobEndsItBeforeItRuns() throws Exception {
        properties.setMaxActivePerUser(5);
        CountDownLatch release = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            release.await();
            return complete(invocation.getArgument(2), Map.of("runId", "run-1"));
        });
        BacktestJobService service = service();
        BacktestJob first = service.submit(params());
        await(first.jobId(), BacktestJob.Status.RUNNING);
        BacktestJob queued = service.submit(params());

        BacktestJob answered = service.cancel(queued.jobId());

        assertThat(answered.status()).isEqualTo(BacktestJob.Status.CANCELLED);
        release.countDown();
        await(first.jobId(), BacktestJob.Status.SUCCEEDED);
        Thread.sleep(100);
        verify(executor, times(1)).executeJob(any(), any(), any());
        assertThat(store.find(queued.jobId()).orElseThrow().status()).isEqualTo(BacktestJob.Status.CANCELLED);
    }

    @Test
    @DisplayName("已结束的任务不能再取消（409）")
    void finishedJobCannotBeCancelled() throws Exception {
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> complete(invocation.getArgument(2), Map.of("runId", "run-1")));
        BacktestJobService service = service();
        BacktestJob job = service.submit(params());
        await(job.jobId(), BacktestJob.Status.SUCCEEDED);

        assertThatThrownBy(() -> service.cancel(job.jobId()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getHttpStatus().value()).isEqualTo(409);
    }

    @Test
    @DisplayName("他人的任务对普通用户不可见（404）；同租户管理员可见，其他租户不可见")
    void jobsAreScopedToTheirOwner() throws Exception {
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> complete(invocation.getArgument(2), Map.of("runId", "run-1")));
        BacktestJobService service = service();
        BacktestJob job = service.submit(params());
        await(job.jobId(), BacktestJob.Status.SUCCEEDED);

        login(8L, 42L, "ROLE_USER");
        assertThatThrownBy(() -> service.get(job.jobId()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getHttpStatus().value()).isEqualTo(404);
        assertThatThrownBy(() -> service.cancel(job.jobId())).isInstanceOf(BusinessException.class);
        login(9L, 42L, "ROLE_ADMIN");
        assertThat(service.get(job.jobId()).jobId()).isEqualTo(job.jobId());
        login(9L, 43L, "ROLE_ADMIN");
        assertThatThrownBy(() -> service.get(job.jobId())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.get("0123456789abcdef0123456789abcdef")).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("其他实例登记的取消由心跳执行")
    void heartbeatAppliesCancelsRequestedElsewhere() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            started.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException interrupted) {
                // 与执行器的检查点一致：中断后以 CancellationException 结束
                throw new CancellationException("backtest cancelled");
            }
            return complete(invocation.getArgument(2), Map.of("runId", "never"));
        });
        BacktestJobService service = service();
        BacktestJob job = service.submit(params());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        store.requestCancel(job.jobId());
        now.set(T0.plusSeconds(15));
        service.heartbeat();

        BacktestJob cancelled = await(job.jobId(), BacktestJob.Status.CANCELLED);
        assertThat(cancelled.finishedAt()).isEqualTo(T0.plusSeconds(15));
    }

    @Test
    @DisplayName("心跳过期的他处任务判为失联失败；本实例仍在执行的任务不受影响")
    void staleJobsOfLostWorkersAreFailed() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            release.await();
            return complete(invocation.getArgument(2), Map.of("runId", "run-1"));
        });
        BacktestJobService service = service();
        BacktestJob mine = service.submit(params());
        await(mine.jobId(), BacktestJob.Status.RUNNING);
        BacktestJob orphan = new BacktestJob("ffffffffffffffffffffffffffffffff", 42L, 7L, BacktestJob.Status.RUNNING,
                BacktestJob.Phase.RUNNING_STRATEGY, false, "{}", null, null, null, "api-dead", T0, T0, null, T0);
        store.put(orphan);

        now.set(T0.plusSeconds(121));
        service.reapStale();

        BacktestJob lost = store.find(orphan.jobId()).orElseThrow();
        assertThat(lost.status()).isEqualTo(BacktestJob.Status.FAILED);
        assertThat(lost.errorCode()).isEqualTo(BacktestJobService.WORKER_LOST_CODE);
        assertThat(lost.errorMessage()).isEqualTo(BacktestJobService.WORKER_LOST_MESSAGE);
        assertThat(store.find(mine.jobId()).orElseThrow().status()).isEqualTo(BacktestJob.Status.RUNNING);
        release.countDown();
        await(mine.jobId(), BacktestJob.Status.SUCCEEDED);
    }

    @Test
    @DisplayName("任务被判失联后执行才结束：不把失败改写为成功，也不再推进阶段")
    void aJobFailedMeanwhileStaysFailed() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(executor.executeJob(any(), any(), any())).thenAnswer(invocation -> {
            started.countDown();
            release.await();
            BacktestRunExecutor.Progress progress = invocation.getArgument(1);
            progress.enter(BacktestJob.Phase.PERSISTING);
            return complete(invocation.getArgument(2), Map.of("runId", "late"));
        });
        BacktestJob job = service().submit(params());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        store.markFailed(job.jobId(), BacktestJobService.WORKER_LOST_CODE, BacktestJobService.WORKER_LOST_MESSAGE, T0);

        release.countDown();
        Thread.sleep(200);

        BacktestJob after = store.find(job.jobId()).orElseThrow();
        assertThat(after.status()).isEqualTo(BacktestJob.Status.FAILED);
        assertThat(after.runId()).isNull();
    }

    @Test
    @DisplayName("取消在策略逐根循环中生效：中断后策略以 CancellationException 结束")
    void strategyLoopStopsWhenInterrupted() {
        com.crypto.api.service.strategy.TradingStrategy strategy =
                com.crypto.api.service.strategy.StrategyLatestSignalParityTest.registry().resolve("MACD");
        List<com.crypto.common.entity.KlineData> klines =
                com.crypto.api.service.strategy.StrategyLatestSignalParityTest.series(200);
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> strategy.run(klines,
                    com.crypto.api.service.strategy.StrategyLatestSignalParityTest.params("MACD")))
                    .isInstanceOf(CancellationException.class);
        } finally {
            Thread.interrupted();
        }
    }

    private static void login(Long userId, Long tenantId, String role) {
        AuthContext context = new AuthContext();
        context.setUserId(userId);
        context.setTenantId(tenantId);
        context.setRoles(List.of(role));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("user", null, List.of());
        authentication.setDetails(context);
        SecurityContextHolder.setContext(new SecurityContextImpl(authentication));
    }
}
