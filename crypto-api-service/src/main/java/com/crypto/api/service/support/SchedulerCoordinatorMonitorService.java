package com.crypto.api.service.support;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Scheduler coordinator observability service.
 *
 * <p>Exposes which logical scheduled jobs are currently locked, who owns the
 * lock, whether execution has fallen back to local mode, and whether recent
 * fallback events should block a release gate.</p>
 */
@Service
@RequiredArgsConstructor
public class SchedulerCoordinatorMonitorService {

    private final StringRedisTemplate stringRedisTemplate;
    private final RedisScheduledJobCoordinator redisScheduledJobCoordinator;
    private final LocalScheduledJobCoordinator localScheduledJobCoordinator;

    @Value("${crypto.scheduler.observed-jobs:feature-snapshot-build,rule-based-signal-inference,rule-based-drift-monitor,signal-outcome-evaluation,dq-metrics-persist,source-health-metrics-persist,storage-governance-auto-lifecycle,storage-governance-snapshot,strategy-monitor}")
    private String observedJobsConfig;

    @Value("${crypto.scheduler.fallback-alert-window-ms:300000}")
    private long fallbackAlertWindowMs = 300_000L;

    public CoordinatorHealthSnapshot evaluate() {
        long now = System.currentTimeMillis();
        boolean redisMode = redisScheduledJobCoordinator.isRedisModeConfigured();
        List<String> observedJobs = parseObservedJobs(observedJobsConfig);
        Map<String, LocalScheduledJobCoordinator.LocalJobSnapshot> localJobs = localScheduledJobCoordinator.snapshotActiveJobs();
        Map<String, RedisScheduledJobCoordinator.DistributedJobSnapshot> distributedJobs =
                redisScheduledJobCoordinator.snapshotActiveJobs();

        List<JobLockSnapshot> jobs = new ArrayList<>(observedJobs.size());
        List<String> reasons = new ArrayList<>();
        for (String jobName : observedJobs) {
            JobLockSnapshot job;
            try {
                job = evaluateJob(jobName, redisMode, localJobs, distributedJobs, now);
            } catch (Exception ex) {
                job = new JobLockSnapshot(
                        jobName,
                        "ERROR",
                        false,
                        redisMode ? "redis" : "local",
                        "",
                        "",
                        0L,
                        -1L,
                        -1L,
                        0L,
                        0L,
                        0,
                        "",
                        false,
                        0L,
                        false,
                        0L,
                        "",
                        false,
                        ScheduledJobCoordinator.FailureReason.MONITOR_READ_FAILED.name()
                );
            }
            jobs.add(job);
            if (isJobRisk(job.status())) {
                reasons.add(job.jobName() + "=" + job.status());
            }
        }
        if (redisMode && jobs.stream().noneMatch(this::isRedisMonitorReadFailure)) {
            redisScheduledJobCoordinator.recordRedisAccessSuccess();
        }

        long lastFallbackAt = redisScheduledJobCoordinator.lastFallbackAtMs();
        long lastFallbackAgeMs = lastFallbackAt > 0L ? Math.max(now - lastFallbackAt, 0L) : -1L;
        boolean activeLocalFallback = jobs.stream().anyMatch(job -> "local-fallback".equals(job.lockMode()));
        boolean recentFallback = lastFallbackAt > 0L && lastFallbackAgeMs <= fallbackAlertWindowMs;
        boolean unrecoveredRecentFallback = recentFallback && !redisScheduledJobCoordinator.redisRecoveredSinceLastFallback();
        if (unrecoveredRecentFallback) {
            reasons.add("recentLocalFallback=" + redisScheduledJobCoordinator.lastFallbackJobName());
        }

        long lastExecutionGuardSkipAt = redisScheduledJobCoordinator.lastExecutionGuardSkipAtMs();
        long lastExecutionGuardSkipAgeMs = lastExecutionGuardSkipAt > 0L
                ? Math.max(now - lastExecutionGuardSkipAt, 0L)
                : -1L;
        if (redisMode && !redisScheduledJobCoordinator.executionGuardEnabled()) {
            reasons.add("executionGuardDisabled");
        }
        if (redisMode && !redisScheduledJobCoordinator.interruptOnOwnershipLost()) {
            reasons.add("ownershipLostInterruptDisabled");
        }

        long activeJobCount = jobs.stream().filter(JobLockSnapshot::active).count();
        String effectiveMode;
        if (!redisMode) {
            effectiveMode = "LOCAL";
        } else if (unrecoveredRecentFallback || activeLocalFallback) {
            effectiveMode = "LOCAL_FALLBACK";
        } else {
            effectiveMode = "REDIS";
        }

        String status = "RUNNING";
        if (!redisMode) {
            status = "LOCAL";
        }
        if (!reasons.isEmpty()) {
            status = "DEGRADED";
        }

        boolean ready = reasons.isEmpty();
        return new CoordinatorHealthSnapshot(
                status,
                ready,
                redisScheduledJobCoordinator.configuredMode(),
                effectiveMode,
                redisScheduledJobCoordinator.instanceId(),
                redisScheduledJobCoordinator.fallbackLocalOnError(),
                redisScheduledJobCoordinator.redisLockTtlMs(),
                redisScheduledJobCoordinator.redisLockRenewIntervalMs(),
                redisScheduledJobCoordinator.executionGuardEnabled(),
                redisScheduledJobCoordinator.executionGuardKeyPrefix(),
                redisScheduledJobCoordinator.executionGuardDefaultWindowMs(),
                redisScheduledJobCoordinator.interruptOnOwnershipLost(),
                lastExecutionGuardSkipAt,
                lastExecutionGuardSkipAgeMs,
                redisScheduledJobCoordinator.lastExecutionGuardSkipJobName(),
                redisScheduledJobCoordinator.executionGuardSkipCount(),
                fallbackAlertWindowMs,
                lastFallbackAt,
                lastFallbackAgeMs,
                redisScheduledJobCoordinator.lastFallbackJobName(),
                redisScheduledJobCoordinator.lastFallbackReason(),
                redisScheduledJobCoordinator.fallbackCount(),
                observedJobs,
                activeJobCount,
                jobs,
                reasons
        );
    }

    private JobLockSnapshot evaluateJob(
            String jobName,
            boolean redisMode,
            Map<String, LocalScheduledJobCoordinator.LocalJobSnapshot> localJobs,
            Map<String, RedisScheduledJobCoordinator.DistributedJobSnapshot> distributedJobs,
            long now) {
        LocalScheduledJobCoordinator.LocalJobSnapshot localJob = localJobs.get(jobName);
        RedisScheduledJobCoordinator.DistributedJobSnapshot distributedJob = distributedJobs.get(jobName);
        if (!redisMode) {
            if (localJob != null) {
                return new JobLockSnapshot(
                        jobName,
                        "LOCAL_RUNNING",
                        true,
                        "local",
                        redisScheduledJobCoordinator.instanceId(),
                        "",
                        localJob.startedAtMs(),
                        localJob.ageMs(),
                        -1L,
                        0L,
                        0L,
                        0,
                        "",
                        false,
                        0L,
                        false,
                        0L,
                        "",
                        true,
                        "thread=" + localJob.threadName()
                );
            }
            return new JobLockSnapshot(jobName, "IDLE", false, "local", "", "", 0L, -1L, -1L,
                    0L, 0L, 0, "", false, 0L, false, 0L, "", false, "no active local execution");
        }

        String lockKey = redisScheduledJobCoordinator.buildLockKey(jobName);
        String rawValue = stringRedisTemplate.opsForValue().get(lockKey);
        Long ttlMs = stringRedisTemplate.getExpire(lockKey, TimeUnit.MILLISECONDS);
        if (rawValue != null && !rawValue.isBlank()) {
            RedisScheduledJobCoordinator.LockPayload payload = RedisScheduledJobCoordinator.parseLockValue(rawValue);
            if (payload == null) {
                return new JobLockSnapshot(
                        jobName,
                        "DEGRADED",
                        true,
                        "redis",
                        "",
                        "",
                        0L,
                        -1L,
                        ttlMs == null ? -1L : ttlMs,
                        distributedJob == null ? 0L : distributedJob.lastRenewAttemptAtMs(),
                        distributedJob == null ? 0L : distributedJob.lastRenewSuccessAtMs(),
                        distributedJob == null ? 0 : distributedJob.renewFailureCount(),
                        distributedJob == null ? "" : distributedJob.lastRenewFailureReason(),
                        distributedJob != null && distributedJob.ownerLost(),
                        distributedJob == null ? 0L : distributedJob.lostOwnershipAtMs(),
                        distributedJob != null && distributedJob.interruptRequested(),
                        distributedJob == null ? 0L : distributedJob.interruptRequestedAtMs(),
                        distributedJob == null ? "" : distributedJob.interruptRequestReason(),
                        false,
                        "unparseable-lock-payload"
                );
            }
            long ageMs = payload.acquiredAtMs() > 0L ? Math.max(now - payload.acquiredAtMs(), 0L) : -1L;
            long remainingTtlMs = ttlMs == null ? -1L : ttlMs;
            String status = remainingTtlMs == -2L ? "DEGRADED" : "RUNNING";
            String reason = "owner=" + payload.instanceId();
            if (remainingTtlMs == -2L) {
                reason = "lock-key-expired-during-read";
            } else if (distributedJob != null && distributedJob.ownerLost()) {
                status = "DEGRADED";
                reason = distributedJob.interruptRequested()
                        ? "owner-lost-interrupt-requested"
                        : "owner-lost-renewal";
            } else if (distributedJob != null
                    && distributedJob.renewFailureCount() > 0
                    && distributedJob.lastRenewSuccessAtMs() > 0L
                    && Math.max(now - distributedJob.lastRenewSuccessAtMs(), 0L) > distributedJob.renewIntervalMs() * 2L) {
                status = "DEGRADED";
                reason = "renewal-lagging";
            }
            return new JobLockSnapshot(
                    jobName,
                    status,
                    true,
                    "redis",
                    payload.instanceId(),
                    payload.runId(),
                    payload.acquiredAtMs(),
                    ageMs,
                    remainingTtlMs,
                    distributedJob == null ? 0L : distributedJob.lastRenewAttemptAtMs(),
                    distributedJob == null ? 0L : distributedJob.lastRenewSuccessAtMs(),
                    distributedJob == null ? 0 : distributedJob.renewFailureCount(),
                    distributedJob == null ? "" : distributedJob.lastRenewFailureReason(),
                    distributedJob != null && distributedJob.ownerLost(),
                    distributedJob == null ? 0L : distributedJob.lostOwnershipAtMs(),
                    distributedJob != null && distributedJob.interruptRequested(),
                    distributedJob == null ? 0L : distributedJob.interruptRequestedAtMs(),
                    distributedJob == null ? "" : distributedJob.interruptRequestReason(),
                    payload.instanceId().equals(redisScheduledJobCoordinator.instanceId()),
                    reason
            );
        }

        if (distributedJob != null) {
            String reason = distributedJob.ownerLost()
                    ? (distributedJob.interruptRequested()
                        ? "distributed-lock-lost-interrupt-requested"
                        : "distributed-lock-lost")
                    : "active-job-without-visible-lock";
            return new JobLockSnapshot(
                    jobName,
                    "DEGRADED",
                    true,
                    "redis-orphaned",
                    distributedJob.ownerInstanceId(),
                    distributedJob.runId(),
                    distributedJob.acquiredAtMs(),
                    distributedJob.ageMs(),
                    ttlMs == null ? -1L : ttlMs,
                    distributedJob.lastRenewAttemptAtMs(),
                    distributedJob.lastRenewSuccessAtMs(),
                    distributedJob.renewFailureCount(),
                    distributedJob.lastRenewFailureReason(),
                    distributedJob.ownerLost(),
                    distributedJob.lostOwnershipAtMs(),
                    distributedJob.interruptRequested(),
                    distributedJob.interruptRequestedAtMs(),
                    distributedJob.interruptRequestReason(),
                    true,
                    reason
            );
        }

        if (localJob != null) {
            return new JobLockSnapshot(
                    jobName,
                    "LOCAL_RUNNING",
                    true,
                    "local-fallback",
                    redisScheduledJobCoordinator.instanceId(),
                    "",
                    localJob.startedAtMs(),
                    localJob.ageMs(),
                    -1L,
                    0L,
                    0L,
                    0,
                    "",
                    false,
                    0L,
                    false,
                    0L,
                    "",
                    true,
                    "redis unavailable, local fallback execution"
            );
        }
        return new JobLockSnapshot(jobName, "IDLE", false, "redis", "", "", 0L, -1L, ttlMs == null ? -1L : ttlMs,
                0L, 0L, 0, "", false, 0L, false, 0L, "", false, "no active lock");
    }

    private boolean isJobRisk(String status) {
        return switch (status) {
            case "DEGRADED", "STALE", "ERROR", "UNKNOWN" -> true;
            default -> false;
        };
    }

    private boolean isRedisMonitorReadFailure(JobLockSnapshot job) {
        return job != null
                && "ERROR".equals(job.status())
                && job.reason() != null
                && ScheduledJobCoordinator.FailureReason.MONITOR_READ_FAILED.name().equals(job.reason());
    }

    private List<String> parseObservedJobs(String config) {
        LinkedHashSet<String> jobs = new LinkedHashSet<>();
        if (config != null) {
            for (String candidate : config.split(",")) {
                String normalized = candidate == null ? "" : candidate.trim();
                if (!normalized.isBlank()) {
                    jobs.add(normalized);
                }
            }
        }
        return List.copyOf(jobs);
    }

    public record CoordinatorHealthSnapshot(
            String status,
            boolean ready,
            String configuredMode,
            String effectiveMode,
            String instanceId,
            boolean fallbackLocalOnError,
            long redisLockTtlMs,
            long redisLockRenewIntervalMs,
            boolean executionGuardEnabled,
            String executionGuardKeyPrefix,
            long executionGuardDefaultWindowMs,
            boolean interruptOnOwnershipLost,
            long lastExecutionGuardSkipAt,
            long lastExecutionGuardSkipAgeMs,
            String lastExecutionGuardSkipJobName,
            long executionGuardSkipCount,
            long fallbackAlertWindowMs,
            long lastFallbackAt,
            long lastFallbackAgeMs,
            String lastFallbackJobName,
            String lastFallbackReason,
            long fallbackCount,
            List<String> observedJobs,
            long activeJobCount,
            List<JobLockSnapshot> jobs,
            List<String> reasons
    ) {}

    public record JobLockSnapshot(
            String jobName,
            String status,
            boolean active,
            String lockMode,
            String ownerInstanceId,
            String runId,
            long acquiredAt,
            long ageMs,
            long remainingTtlMs,
            long lastRenewAttemptAt,
            long lastRenewSuccessAt,
            int renewFailureCount,
            String lastRenewFailureReason,
            boolean ownerLost,
            long lostOwnershipAt,
            boolean interruptRequested,
            long interruptRequestedAt,
            String interruptRequestReason,
            boolean ownedByCurrentInstance,
            String reason
    ) {}
}
