package com.crypto.api.service.backtest;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * {@link BacktestJobStore} 的 MySQL 实现（表 {@code backtest_jobs}，迁移 V20261104）。
 * 时间列为 UTC 的 DATETIME(3)，以 {@link LocalDateTime} 读写，不经 JVM 默认时区。
 */
@Repository
public class JdbcBacktestJobStore implements BacktestJobStore {

    private static final String ACTIVE = "('QUEUED', 'RUNNING')";

    private static final RowMapper<BacktestJob> ROW = (rs, rowNum) -> new BacktestJob(
            rs.getString("job_id"),
            rs.getObject("tenant_id", Long.class),
            rs.getObject("user_id", Long.class),
            readPersistedEnum(BacktestJob.Status.class, rs.getString("status")),
            readPersistedEnum(BacktestJob.Phase.class, rs.getString("phase")),
            rs.getBoolean("cancel_requested"),
            rs.getString("params_json"),
            rs.getString("run_id") == null ? null : new BacktestJob.RunRef(rs.getString("run_id"),
                    rs.getString("data_source"), rs.getString("engine_mode"), rs.getString("data_version")),
            rs.getObject("error_code", Integer.class),
            rs.getString("error_message"),
            rs.getString("instance_id"),
            rs.getObject("created_at", LocalDateTime.class),
            rs.getObject("started_at", LocalDateTime.class),
            rs.getObject("finished_at", LocalDateTime.class),
            rs.getObject("heartbeat_at", LocalDateTime.class));

    private final JdbcTemplate jdbc;

    public JdbcBacktestJobStore(@Qualifier("mysqlJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(BacktestJob job) {
        jdbc.update("""
                INSERT INTO backtest_jobs (job_id, tenant_id, user_id, status, phase, cancel_requested, params_json,
                    instance_id, created_at, heartbeat_at)
                VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?, ?)
                """,
                job.jobId(), job.tenantId(), job.userId(), job.status().name(), job.phase().name(),
                job.paramsJson(), job.instanceId(), job.createdAt(), job.heartbeatAt());
    }

    @Override
    public Optional<BacktestJob> find(String jobId) {
        List<BacktestJob> rows = jdbc.query("SELECT * FROM backtest_jobs WHERE job_id = ?", ROW, jobId);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<BacktestJob> findAccessible(String jobId, Long tenantId, Long userId, boolean admin) {
        return jdbc.query("""
                SELECT * FROM backtest_jobs
                WHERE job_id = ? AND tenant_id = ? AND (? = TRUE OR user_id = ?)
                """, ROW, jobId, tenantId, admin, userId).stream().findFirst();
    }

    private static <E extends Enum<E>> E readPersistedEnum(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // Enum.valueOf 的异常消息可能包含存储原值。
            throw new DataRetrievalFailureException("Invalid persisted backtest job " + type.getSimpleName());
        }
    }

    @Override
    public int countActive(Long tenantId, Long userId) {
        Integer count = userId == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM backtest_jobs WHERE tenant_id = ? AND user_id IS NULL"
                        + " AND status IN " + ACTIVE, Integer.class, tenantId)
                : jdbc.queryForObject("SELECT COUNT(*) FROM backtest_jobs WHERE tenant_id = ? AND user_id = ?"
                        + " AND status IN " + ACTIVE, Integer.class, tenantId, userId);
        return count == null ? 0 : count;
    }

    @Override
    public boolean markRunning(String jobId, LocalDateTime at) {
        return jdbc.update("""
                UPDATE backtest_jobs SET status = 'RUNNING', phase = 'LOADING_DATA', started_at = ?, heartbeat_at = ?
                WHERE job_id = ? AND status = 'QUEUED' AND cancel_requested = 0
                """, at, at, jobId) == 1;
    }

    @Override
    public boolean markPhase(String jobId, BacktestJob.Phase phase, LocalDateTime at) {
        return jdbc.update("""
                UPDATE backtest_jobs SET phase = ?, heartbeat_at = ?
                WHERE job_id = ? AND status = 'RUNNING' AND phase <> 'PERSISTING' AND cancel_requested = 0
                """, phase.name(), at, jobId) == 1;
    }

    @Override
    public boolean markSucceeded(String jobId, BacktestJob.RunRef run, LocalDateTime at) {
        return jdbc.update("""
                UPDATE backtest_jobs SET status = 'SUCCEEDED', phase = 'DONE', run_id = ?, data_source = ?,
                    engine_mode = ?, data_version = ?, finished_at = ?, heartbeat_at = ?
                WHERE job_id = ? AND status = 'RUNNING' AND phase = 'PERSISTING'
                """, run.runId(), run.dataSource(), run.engineMode(), run.dataVersion(), at, at, jobId) == 1;
    }

    @Override
    public boolean markFailed(String jobId, int errorCode, String errorMessage, LocalDateTime at) {
        return jdbc.update("""
                UPDATE backtest_jobs SET status = 'FAILED', phase = 'DONE', error_code = ?, error_message = ?,
                    finished_at = ?, heartbeat_at = ?
                WHERE job_id = ? AND status IN ('QUEUED', 'RUNNING')
                """, errorCode, truncate(errorMessage), at, at, jobId) == 1;
    }

    @Override
    public boolean markCancelled(String jobId, LocalDateTime at) {
        return jdbc.update("""
                UPDATE backtest_jobs SET status = 'CANCELLED', phase = 'DONE', cancel_requested = 1, finished_at = ?,
                    heartbeat_at = ?
                WHERE job_id = ? AND status IN ('QUEUED', 'RUNNING') AND phase <> 'PERSISTING'
                """, at, at, jobId) == 1;
    }

    @Override
    public boolean requestCancel(String jobId) {
        return jdbc.update("""
                UPDATE backtest_jobs SET cancel_requested = 1
                WHERE job_id = ? AND status IN ('QUEUED', 'RUNNING')
                """, jobId) == 1;
    }

    @Override
    public void heartbeat(Collection<String> jobIds, LocalDateTime at) {
        if (jobIds.isEmpty()) {
            return;
        }
        List<Object> args = new ArrayList<>();
        args.add(at);
        args.addAll(jobIds);
        jdbc.update("UPDATE backtest_jobs SET heartbeat_at = ? WHERE status IN " + ACTIVE
                + " AND job_id IN (" + placeholders(jobIds.size()) + ")", args.toArray());
    }

    @Override
    public Set<String> cancelRequested(Collection<String> jobIds) {
        if (jobIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.queryForList("SELECT job_id FROM backtest_jobs WHERE cancel_requested = 1"
                + " AND job_id IN (" + placeholders(jobIds.size()) + ")", String.class, jobIds.toArray()));
    }

    @Override
    public List<String> failStale(LocalDateTime staleBefore, Collection<String> liveJobIds, int errorCode,
            String errorMessage, LocalDateTime at) {
        List<Object> args = new ArrayList<>();
        args.add(staleBefore);
        StringBuilder where = new StringBuilder("status IN " + ACTIVE + " AND heartbeat_at < ?");
        if (!liveJobIds.isEmpty()) {
            where.append(" AND job_id NOT IN (").append(placeholders(liveJobIds.size())).append(')');
            args.addAll(liveJobIds);
        }
        List<String> stale = jdbc.queryForList("SELECT job_id FROM backtest_jobs WHERE " + where, String.class,
                args.toArray());
        List<String> failed = new ArrayList<>();
        for (String jobId : stale) {
            // 逐个条件更新：查询与更新之间任务可能已经完成或刚刷新心跳
            if (jdbc.update("""
                    UPDATE backtest_jobs SET status = 'FAILED', phase = 'DONE', error_code = ?, error_message = ?,
                        finished_at = ?
                    WHERE job_id = ? AND status IN ('QUEUED', 'RUNNING') AND heartbeat_at < ?
                    """, errorCode, truncate(errorMessage), at, jobId, staleBefore) == 1) {
                failed.add(jobId);
            }
        }
        return failed;
    }

    private static String placeholders(int count) {
        return String.join(", ", java.util.Collections.nCopies(count, "?"));
    }

    private static String truncate(String message) {
        return message == null || message.length() <= 512 ? message : message.substring(0, 512);
    }
}
