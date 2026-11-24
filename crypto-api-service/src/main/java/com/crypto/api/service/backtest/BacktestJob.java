package com.crypto.api.service.backtest;

import java.time.LocalDateTime;

/**
 * 回测任务的一行（FR-13）。时间均为 UTC；没有发生的时间为 null。
 *
 * @param run          成功时的运行与其数据来源；未成功时为 null
 * @param errorCode    失败时的业务码；内部错误为 {@code 500}
 * @param errorMessage 失败原因：业务拒绝时为业务原因，内部错误只给通用说明，不含异常细节
 */
public record BacktestJob(
        String jobId,
        Long tenantId,
        Long userId,
        Status status,
        Phase phase,
        boolean cancelRequested,
        String paramsJson,
        RunRef run,
        Integer errorCode,
        String errorMessage,
        String instanceId,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        LocalDateTime heartbeatAt) {

    /** 成功的任务指向的运行；数据来源字段与同步接口的回答相同，后端没给的为 null。 */
    public record RunRef(String runId, String dataSource, String engineMode, String dataVersion) {
    }

    public String runId() {
        return run == null ? null : run.runId();
    }

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED;

        public boolean active() {
            return this == QUEUED || this == RUNNING;
        }
    }

    /** 执行阶段：只报告做到哪一步，不估算百分比（各阶段耗时随数据量变化，估不准）。 */
    public enum Phase {
        QUEUED, LOADING_DATA, RUNNING_STRATEGY, PERSISTING, DONE
    }
}
