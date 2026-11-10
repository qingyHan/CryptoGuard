package com.crypto.api.service.backtest;

import com.crypto.api.config.BacktestJobProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 回测任务（FR-13）：提交后立即返回任务 ID，在本实例的有界线程池中执行，状态落库供轮询与取消。
 *
 * <ul>
 * <li>上限：每个用户进行中的任务数按库计数（跨实例）；本实例并发与排队由有界线程池限定，满则 503，不无限排队</li>
 * <li>身份：执行线程沿用提交者的安全上下文，运行记录归属与同步接口相同</li>
 * <li>取消：排队中的直接取消；执行中的登记取消并中断执行线程，在下一个检查点停止，不入库</li>
 * <li>失联：执行实例定期刷新心跳；心跳过期的进行中任务（实例崩溃或重启）标为失败，不会永远显示「执行中」</li>
 * </ul>
 */
@Slf4j
@Service
public class BacktestJobService {

    static final int WORKER_LOST_CODE = BizCode.SERVICE_UNAVAILABLE.getCode();
    static final String WORKER_LOST_MESSAGE = "backtest worker was lost (service restarted or stopped)";
    static final int INTERNAL_CODE = 500;
    static final String INTERNAL_MESSAGE = "backtest failed due to an internal error";

    /** 本实例正在排队或执行的任务。 */
    private final Map<String, LocalJob> local = new ConcurrentHashMap<>();

    /**
     * 本实例对一个任务的控制柄。取消靠中断执行线程实现，但开始保存结果后不再中断：运行记录即将或已经入库，
     * 此时中断只会让「成功」写不进库，留下有运行记录却显示失败的任务。
     */
    private static final class LocalJob {
        private Future<?> future;
        private boolean started;
        private boolean cancelling;
        private boolean persisting;

        synchronized void attach(Future<?> submitted) {
            future = submitted;
            if (cancelling) {
                submitted.cancel(true);
            }
        }

        synchronized boolean start() {
            started = true;
            return !cancelling;
        }

        /** 请求中断；已开始保存结果时为时已晚，返回 false。 */
        synchronized boolean interrupt() {
            if (persisting) {
                return false;
            }
            cancelling = true;
            if (future != null) {
                future.cancel(true);
            }
            return true;
        }

        /** 进入保存阶段：此后不再中断；已在取消则不进入。 */
        synchronized void commit() {
            if (cancelling) {
                throw new CancellationException("backtest cancelled");
            }
            persisting = true;
        }

        synchronized boolean started() {
            return started;
        }

        synchronized boolean cancelling() {
            return cancelling;
        }
    }

    private final BacktestJobStore store;
    private final BacktestRunExecutor executor;
    private final BacktestJobProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService pool;
    private final Supplier<LocalDateTime> clock;
    private final String instanceId;

    @Autowired
    public BacktestJobService(BacktestJobStore store, BacktestRunExecutor executor,
            BacktestJobProperties properties, ObjectMapper objectMapper) {
        this(store, executor, properties, objectMapper, boundedPool(properties), DateTimeUtil::nowUtc,
                "api-" + UUID.randomUUID().toString().substring(0, 8));
    }

    BacktestJobService(BacktestJobStore store, BacktestRunExecutor executor, BacktestJobProperties properties,
            ObjectMapper objectMapper, ExecutorService pool, Supplier<LocalDateTime> clock, String instanceId) {
        this.store = store;
        this.executor = executor;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.pool = pool;
        this.clock = clock;
        this.instanceId = instanceId;
    }

    private static ExecutorService boundedPool(BacktestJobProperties properties) {
        AtomicInteger seq = new AtomicInteger();
        return new ThreadPoolExecutor(properties.getMaxConcurrent(), properties.getMaxConcurrent(),
                0L, TimeUnit.MILLISECONDS,
                properties.getQueueCapacity() == 0
                        ? new SynchronousQueue<>()
                        : new ArrayBlockingQueue<>(properties.getQueueCapacity()),
                runnable -> {
                    Thread thread = new Thread(runnable, "backtest-job-" + seq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    /** 提交回测任务；参数先按同步接口的规则校验，有误立即 400。 */
    public BacktestJob submit(BacktestParams params) {
        executor.validate(params);
        Long tenantId = CurrentUserContext.requireTenantId();
        Long userId = CurrentUserContext.userIdOrNull();
        // 计数与插入之间有并发窗口：同一用户同时提交可能短暂超出 1 个，可接受（上限用于防滥用，不是配额结算）
        if (store.countActive(tenantId, userId) >= properties.getMaxActivePerUser()) {
            throw new BusinessException(BizCode.BACKTEST_JOB_LIMIT,
                    "at most " + properties.getMaxActivePerUser() + " backtest jobs may be queued or running");
        }
        LocalDateTime now = clock.get();
        BacktestJob job = new BacktestJob(UUID.randomUUID().toString().replace("-", ""), tenantId, userId,
                BacktestJob.Status.QUEUED, BacktestJob.Phase.QUEUED, false, toJson(params), null, null, null,
                instanceId, now, null, null, now);
        store.insert(job);
        // 先登记再执行：执行线程可能在 submit 返回前就开始
        LocalJob handle = new LocalJob();
        local.put(job.jobId(), handle);
        try {
            handle.attach(pool.submit(new DelegatingSecurityContextRunnable(() -> run(job.jobId(), params, handle))));
        } catch (RejectedExecutionException full) {
            local.remove(job.jobId());
            store.markFailed(job.jobId(), BizCode.BACKTEST_JOB_QUEUE_FULL.getCode(), "backtest queue is full",
                    clock.get());
            throw new BusinessException(BizCode.BACKTEST_JOB_QUEUE_FULL,
                    "backtest queue is full, try again later");
        }
        return job;
    }

    public BacktestJob get(String jobId) {
        return accessible(jobId);
    }

    /**
     * 取消：排队中立即结束；执行中登记取消并中断，返回时可能仍为 RUNNING（已登记取消）；
     * 已在保存结果（PERSISTING）时为时已晚，任务照常成功。已结束为 409。
     */
    public BacktestJob cancel(String jobId) {
        BacktestJob job = accessible(jobId);
        if (!job.status().active() || !store.requestCancel(jobId)) {
            throw new BusinessException(BizCode.BACKTEST_JOB_FINISHED, "backtest job has already finished");
        }
        if (job.status() == BacktestJob.Status.QUEUED) {
            // 还没开始：直接结束；若恰好已被线程领走，markRunning 会因 cancel_requested 失败而不执行
            store.markCancelled(jobId, clock.get());
        }
        interruptLocal(jobId);
        return store.find(jobId).orElseThrow();
    }

    private void run(String jobId, BacktestParams params, LocalJob handle) {
        try {
            if (!handle.start() || !store.markRunning(jobId, clock.get())) {
                // 排队期间已被取消或判失联
                clearInterrupt();
                store.markCancelled(jobId, clock.get());
                return;
            }
            Map<String, Object> outcome = executor.execute(params, phase -> {
                if (phase == BacktestJob.Phase.PERSISTING) {
                    handle.commit();
                }
                if (!store.markPhase(jobId, phase, clock.get())) {
                    throw new CancellationException("backtest job is no longer running");
                }
            });
            BacktestJob.RunRef run = new BacktestJob.RunRef(String.valueOf(outcome.get("runId")),
                    textOrNull(outcome.get("dataSource")), textOrNull(outcome.get("engineMode")),
                    textOrNull(outcome.get("dataVersion")));
            if (!store.markSucceeded(jobId, run, clock.get())) {
                log.warn("Backtest job finished after it left RUNNING: jobId={}, runId={}", jobId, outcome.get("runId"));
            }
        } catch (CancellationException cancelled) {
            clearInterrupt();
            store.markCancelled(jobId, clock.get());
        } catch (BusinessException rejected) {
            clearInterrupt();
            store.markFailed(jobId, rejected.getBizCode(), rejected.getMessage(), clock.get());
        } catch (IllegalArgumentException rejected) {
            // 同步接口经 GlobalExceptionHandler 以 400 与原因回答（如 K 线不足预热）；任务保持同一口径
            clearInterrupt();
            store.markFailed(jobId, BizCode.BACKTEST_PARAM_INVALID.getCode(), rejected.getMessage(), clock.get());
        } catch (RuntimeException failure) {
            // 连接池等底层调用会吞掉中断标记，再以自己的异常结束：取消与否以控制柄为准
            if (clearInterrupt() | handle.cancelling()) {
                // 中断让底层调用以各自的异常结束：按取消处理
                store.markCancelled(jobId, clock.get());
            } else {
                log.error("Backtest job failed: jobId={}", jobId, failure);
                store.markFailed(jobId, INTERNAL_CODE, INTERNAL_MESSAGE, clock.get());
            }
        } finally {
            local.remove(jobId);
        }
    }

    /**
     * 清除并返回执行线程的中断标记。取消靠中断执行线程实现，而连接池以可中断方式取连接：
     * 不先清除，记录「已取消」的那次写库本身就会失败，任务停在 RUNNING 直到被判失联。
     */
    private static boolean clearInterrupt() {
        return Thread.interrupted();
    }

    /** 刷新本实例任务的心跳，并执行其他实例登记的取消。 */
    @Scheduled(fixedDelayString = "${crypto.backtest.jobs.heartbeat-interval-ms:15000}")
    public void heartbeat() {
        Set<String> live = Set.copyOf(local.keySet());
        if (live.isEmpty()) {
            return;
        }
        store.heartbeat(live, clock.get());
        for (String jobId : store.cancelRequested(live)) {
            interruptLocal(jobId);
        }
    }

    /** 心跳过期的进行中任务标为失败（执行实例已不在）；本实例仍持有的任务不受影响。 */
    @Scheduled(initialDelay = 0L, fixedDelayString = "${crypto.backtest.jobs.heartbeat-interval-ms:15000}")
    public void reapStale() {
        LocalDateTime now = clock.get();
        for (String jobId : store.failStale(now.minusNanos(properties.getStaleAfterMs() * 1_000_000L),
                Set.copyOf(local.keySet()), WORKER_LOST_CODE, WORKER_LOST_MESSAGE, now)) {
            log.warn("Backtest job lost its worker and was marked failed: jobId={}", jobId);
        }
    }

    @PreDestroy
    void shutdown() {
        // 中断执行中的任务；未结束的行由下一个实例按心跳过期判为失联
        pool.shutdownNow();
    }

    private void interruptLocal(String jobId) {
        LocalJob handle = local.get(jobId);
        if (handle != null && handle.interrupt() && !handle.started()) {
            // 尚未开始就被取消的任务不会再运行，也就不会自行移除登记
            local.remove(jobId);
        }
    }

    private BacktestJob accessible(String jobId) {
        Long tenantId = CurrentUserContext.requireTenantId();
        BacktestJob job = store.find(jobId).orElse(null);
        if (job == null || !Objects.equals(job.tenantId(), tenantId)
                || (!CurrentUserContext.isAdmin() && !Objects.equals(job.userId(), CurrentUserContext.userIdOrNull()))) {
            throw new BusinessException(BizCode.BACKTEST_JOB_NOT_FOUND, "backtest job not found");
        }
        return job;
    }

    private static String textOrNull(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String toJson(BacktestParams params) {
        try {
            return objectMapper.writeValueAsString(params);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("backtest params cannot be serialized", ex);
        }
    }
}
