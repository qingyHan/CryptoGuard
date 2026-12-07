package com.crypto.api.service.backtest;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 回测任务的持久化。状态迁移都是带前置状态的条件更新：返回 false 表示任务已不在该前置状态
 * （例如已被取消或已被判失联），调用方据此放弃本次迁移，而不是覆盖别人的结论。
 */
public interface BacktestJobStore {

    void insert(BacktestJob job);

    Optional<BacktestJob> find(String jobId);

    /** 只读取同租户的任务，普通用户还必须是提交者。 */
    Optional<BacktestJob> findAccessible(String jobId, Long tenantId, Long userId, boolean admin);

    /** 某用户进行中（排队或执行）的任务数，跨实例。 */
    int countActive(Long tenantId, Long userId);

    /** QUEUED → RUNNING（未请求取消时）。 */
    boolean markRunning(String jobId, LocalDateTime at);

    /** 未取消的 RUNNING 中推进阶段；进入 PERSISTING 后不再回退。 */
    boolean markPhase(String jobId, BacktestJob.Phase phase, LocalDateTime at);

    /** RUNNING/PERSISTING → SUCCEEDED；调用方与运行及来源写入共用 MySQL 事务。 */
    boolean markSucceeded(String jobId, BacktestJob.RunRef run, LocalDateTime at);

    /** 进行中 → FAILED。 */
    boolean markFailed(String jobId, int errorCode, String errorMessage, LocalDateTime at);

    /** 尚未进入 PERSISTING 的进行中任务 → CANCELLED。 */
    boolean markCancelled(String jobId, LocalDateTime at);

    /** 进行中的任务登记取消请求；任务已结束时返回 false。 */
    boolean requestCancel(String jobId);

    /** 刷新本实例进行中任务的心跳。 */
    void heartbeat(Collection<String> jobIds, LocalDateTime at);

    /** 这些任务中已被请求取消的（可能由其他实例登记）。 */
    Set<String> cancelRequested(Collection<String> jobIds);

    /** 心跳早于 {@code staleBefore} 且不在 {@code liveJobIds} 中的进行中任务标为失联失败，返回其 ID。 */
    List<String> failStale(LocalDateTime staleBefore, Collection<String> liveJobIds, int errorCode,
            String errorMessage, LocalDateTime at);
}
