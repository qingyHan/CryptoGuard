package com.crypto.api.service.backtest;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * 与 {@link JdbcBacktestJobStore} 同一条件更新语义的内存实现，供服务层单测使用（JDBC 实现另有 MySQL 集成测试）。
 * 写入在线程被中断时失败，与真实连接池相同——真实栈上取消后状态写不进库的问题就出在这里。
 */
class InMemoryBacktestJobStore implements BacktestJobStore {

    private final Map<String, BacktestJob> rows = new LinkedHashMap<>();

    @Override
    public synchronized void insert(BacktestJob job) {
        if (rows.putIfAbsent(job.jobId(), job) != null) {
            throw new IllegalStateException("duplicate job " + job.jobId());
        }
    }

    @Override
    public synchronized Optional<BacktestJob> find(String jobId) {
        return Optional.ofNullable(rows.get(jobId));
    }

    @Override
    public synchronized Optional<BacktestJob> findAccessible(String jobId, Long tenantId, Long userId, boolean admin) {
        return find(jobId).filter(job -> Objects.equals(job.tenantId(), tenantId))
                .filter(job -> admin || (userId != null && userId.equals(job.userId())));
    }

    @Override
    public synchronized int countActive(Long tenantId, Long userId) {
        return (int) rows.values().stream()
                .filter(job -> Objects.equals(job.tenantId(), tenantId) && Objects.equals(job.userId(), userId))
                .filter(job -> job.status().active())
                .count();
    }

    @Override
    public synchronized boolean markRunning(String jobId, LocalDateTime at) {
        return update(jobId, job -> job.status() == BacktestJob.Status.QUEUED && !job.cancelRequested(),
                job -> with(job, BacktestJob.Status.RUNNING, BacktestJob.Phase.LOADING_DATA, job.cancelRequested(),
                        null, null, null, at, null, at));
    }

    @Override
    public synchronized boolean markPhase(String jobId, BacktestJob.Phase phase, LocalDateTime at) {
        return update(jobId, job -> job.status() == BacktestJob.Status.RUNNING
                        && job.phase() != BacktestJob.Phase.PERSISTING && !job.cancelRequested(),
                job -> with(job, job.status(), phase, job.cancelRequested(), null, null, null, job.startedAt(),
                        null, at));
    }

    @Override
    public synchronized boolean markSucceeded(String jobId, BacktestJob.RunRef runId, LocalDateTime at) {
        return update(jobId, job -> job.status() == BacktestJob.Status.RUNNING
                        && job.phase() == BacktestJob.Phase.PERSISTING,
                job -> with(job, BacktestJob.Status.SUCCEEDED, BacktestJob.Phase.DONE, job.cancelRequested(), runId,
                        null, null, job.startedAt(), at, at));
    }

    @Override
    public synchronized boolean markFailed(String jobId, int errorCode, String errorMessage, LocalDateTime at) {
        return update(jobId, job -> job.status().active(),
                job -> with(job, BacktestJob.Status.FAILED, BacktestJob.Phase.DONE, job.cancelRequested(), null,
                        errorCode, errorMessage, job.startedAt(), at, at));
    }

    @Override
    public synchronized boolean markCancelled(String jobId, LocalDateTime at) {
        return update(jobId, job -> job.status().active() && job.phase() != BacktestJob.Phase.PERSISTING,
                job -> with(job, BacktestJob.Status.CANCELLED, BacktestJob.Phase.DONE, true, null, null, null,
                        job.startedAt(), at, at));
    }

    @Override
    public synchronized boolean requestCancel(String jobId) {
        return update(jobId, job -> job.status().active(),
                job -> with(job, job.status(), job.phase(), true, null, null, null, job.startedAt(), null,
                        job.heartbeatAt()));
    }

    @Override
    public synchronized void heartbeat(Collection<String> jobIds, LocalDateTime at) {
        for (String jobId : jobIds) {
            update(jobId, job -> job.status().active(),
                    job -> with(job, job.status(), job.phase(), job.cancelRequested(), null, null, null,
                            job.startedAt(), null, at));
        }
    }

    @Override
    public synchronized Set<String> cancelRequested(Collection<String> jobIds) {
        Set<String> requested = new HashSet<>();
        for (String jobId : jobIds) {
            BacktestJob job = rows.get(jobId);
            if (job != null && job.cancelRequested()) {
                requested.add(jobId);
            }
        }
        return requested;
    }

    @Override
    public synchronized List<String> failStale(LocalDateTime staleBefore, Collection<String> liveJobIds,
            int errorCode, String errorMessage, LocalDateTime at) {
        List<String> failed = new ArrayList<>();
        for (BacktestJob job : List.copyOf(rows.values())) {
            if (job.status().active() && job.heartbeatAt().isBefore(staleBefore) && !liveJobIds.contains(job.jobId())) {
                rows.put(job.jobId(), with(job, BacktestJob.Status.FAILED, BacktestJob.Phase.DONE,
                        job.cancelRequested(), null, errorCode, errorMessage, job.startedAt(), at, job.heartbeatAt()));
                failed.add(job.jobId());
            }
        }
        return failed;
    }

    /** 直接改写一行（模拟其他实例或旧进程留下的状态）。 */
    synchronized void put(BacktestJob job) {
        rows.put(job.jobId(), job);
    }

    private boolean update(String jobId, java.util.function.Predicate<BacktestJob> when, UnaryOperator<BacktestJob> change) {
        // 与真实连接池一致：被中断的线程取连接会失败（Druid 以可中断方式等待连接）
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("interrupted while acquiring a connection");
        }
        BacktestJob job = rows.get(jobId);
        if (job == null || !when.test(job)) {
            return false;
        }
        rows.put(jobId, change.apply(job));
        return true;
    }

    private static BacktestJob with(BacktestJob job, BacktestJob.Status status, BacktestJob.Phase phase,
            boolean cancelRequested, BacktestJob.RunRef runId, Integer errorCode, String errorMessage, LocalDateTime startedAt,
            LocalDateTime finishedAt, LocalDateTime heartbeatAt) {
        return new BacktestJob(job.jobId(), job.tenantId(), job.userId(), status, phase, cancelRequested,
                job.paramsJson(), runId == null ? job.run() : runId,
                errorCode == null ? job.errorCode() : errorCode,
                errorMessage == null ? job.errorMessage() : errorMessage,
                job.instanceId(), job.createdAt(), startedAt, finishedAt == null ? job.finishedAt() : finishedAt,
                heartbeatAt);
    }
}
