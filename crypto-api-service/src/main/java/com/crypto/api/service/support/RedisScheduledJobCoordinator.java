package com.crypto.api.service.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Redis-backed scheduled job coordinator with local fallback.
 *
 * <p>Uses SET NX PX semantics via Spring Data Redis to ensure only one
 * instance runs a logical job at a time across replicas. Development may
 * optionally fall back to the local-process coordinator when Redis is
 * unavailable; production disables that fallback to avoid duplicate jobs.</p>
 */
@Slf4j
@Primary
@Component
public class RedisScheduledJobCoordinator implements ScheduledJobCoordinator {

    static final String LOCK_VALUE_SEPARATOR = "|";

    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT;
    private static final DefaultRedisScript<Long> RENEW_LOCK_SCRIPT;

    static {
        RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>();
        RELEASE_LOCK_SCRIPT.setScriptText(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
                "  return redis.call('DEL', KEYS[1]) " +
                "else " +
                "  return 0 " +
                "end"
        );
        RELEASE_LOCK_SCRIPT.setResultType(Long.class);

        RENEW_LOCK_SCRIPT = new DefaultRedisScript<>();
        RENEW_LOCK_SCRIPT.setScriptText(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
                "  return redis.call('PEXPIRE', KEYS[1], ARGV[2]) " +
                "else " +
                "  return 0 " +
                "end"
        );
        RENEW_LOCK_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate stringRedisTemplate;
    private final LocalScheduledJobCoordinator localScheduledJobCoordinator;
    private final ConcurrentMap<String, ActiveDistributedJobExecution> activeDistributedJobs = new ConcurrentHashMap<>();
    private final AtomicLong lastFallbackAtMs = new AtomicLong(0L);
    private final AtomicLong fallbackCount = new AtomicLong(0L);
    private final AtomicReference<String> lastFallbackReason = new AtomicReference<>("");
    private final AtomicReference<String> lastFallbackJobName = new AtomicReference<>("");
    private final AtomicLong lastRedisAccessSuccessAtMs = new AtomicLong(0L);
    private final AtomicLong lastExecutionGuardSkipAtMs = new AtomicLong(0L);
    private final AtomicLong executionGuardSkipCount = new AtomicLong(0L);
    private final AtomicReference<String> lastExecutionGuardSkipJobName = new AtomicReference<>("");

    @Value("${crypto.scheduler.coordinator.mode:redis}")
    private String coordinatorMode = "redis";

    @Value("${crypto.scheduler.lock-key-prefix:scheduler:lock:}")
    private String lockKeyPrefix = "scheduler:lock:";

    @Value("${crypto.scheduler.redis-lock-ttl-ms:900000}")
    private long redisLockTtlMs = 900_000L;

    @Value("${crypto.scheduler.redis-lock-renew-interval-ms:300000}")
    private long redisLockRenewIntervalMs = 300_000L;

    @Value("${crypto.scheduler.execution-guard-enabled:true}")
    private boolean executionGuardEnabled = true;

    @Value("${crypto.scheduler.execution-guard-key-prefix:scheduler:guard:}")
    private String executionGuardKeyPrefix = "scheduler:guard:";

    @Value("${crypto.scheduler.execution-guard-default-window-ms:60000}")
    private long executionGuardDefaultWindowMs = 60_000L;

    @Value("${crypto.scheduler.execution-guard-windows-ms:feature-snapshot-build=60000,rule-based-signal-inference=60000,rule-based-drift-monitor=3600000,signal-outcome-evaluation=300000,dq-metrics-persist=60000,source-health-metrics-persist=60000,storage-governance-auto-lifecycle=86400000,storage-governance-snapshot=300000,strategy-monitor=10000,alert-notification-retry=300000,cognition-case-backfill=300000,cognition-narrative-daily=86400000,cognition-narrative-weekly=604800000}")
    private String executionGuardWindowsConfig;

    @Value("${crypto.scheduler.interrupt-on-ownership-lost:true}")
    private boolean interruptOnOwnershipLost = true;

    @Value("${crypto.scheduler.fallback-local-on-error:true}")
    private boolean fallbackLocalOnError = true;

    @Value("${crypto.scheduler.instance-id:${spring.application.name:crypto-api-service}}")
    private String instanceId = "crypto-api-service";

    public RedisScheduledJobCoordinator(
            StringRedisTemplate stringRedisTemplate,
            LocalScheduledJobCoordinator localScheduledJobCoordinator) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.localScheduledJobCoordinator = localScheduledJobCoordinator;
    }

    @Override
    public boolean run(String jobName, Runnable action) {
        validate(jobName, action);

        if (!isRedisMode()) {
            return localScheduledJobCoordinator.run(jobName, action);
        }

        long acquiredAtMs = System.currentTimeMillis();
        String lockKey = buildLockKey(jobName);
        String token = buildLockValue(acquiredAtMs);
        try {
            ValueOperations<String, String> valueOps = stringRedisTemplate.opsForValue();
            Boolean acquired = valueOps.setIfAbsent(lockKey, token, Duration.ofMillis(redisLockTtlMs));
            recordRedisAccessSuccess();
            if (!Boolean.TRUE.equals(acquired)) {
                log.info("Skip scheduled job because distributed lock is already active: {}", jobName);
                return false;
            }
        } catch (Exception ex) {
            if (fallbackLocalOnError) {
                recordFallback(jobName, ex);
                log.warn("Redis scheduled-job coordinator unavailable, fallback to local mode for {}: {}",
                        jobName, ex.getClass().getSimpleName());
                return localScheduledJobCoordinator.run(jobName, action);
            }
            log.error("Redis scheduled-job coordinator unavailable and fallback disabled: jobName={} errorType={}",
                    jobName, ex.getClass().getSimpleName());
            throw ex;
        }

        LockPayload payload = parseLockValue(token);
        if (!tryAcquireExecutionGuard(jobName, token, payload == null ? "" : payload.runId())) {
            tryRelease(lockKey, token, jobName);
            return false;
        }
        ActiveDistributedJobExecution execution = new ActiveDistributedJobExecution(
                jobName,
                lockKey,
                payload == null ? instanceId : payload.instanceId(),
                payload == null ? "" : payload.runId(),
                acquiredAtMs,
                normalizedRenewIntervalMs(),
                redisLockTtlMs,
                Thread.currentThread()
        );
        activeDistributedJobs.put(jobName, execution);
        RenewalHandle renewalHandle = startLockRenewal(jobName, lockKey, token, execution);

        long startedAt = System.nanoTime();
        try {
            log.debug("Start distributed scheduled job: {}", jobName);
            action.run();
            return true;
        } catch (RuntimeException | Error ex) {
            log.error("Distributed scheduled job failed: jobName={} errorType={}", jobName, ex.getClass().getSimpleName());
            throw ex;
        } finally {
            stopLockRenewal(renewalHandle);
            activeDistributedJobs.remove(jobName);
            tryRelease(lockKey, token, jobName);
            long durationMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            log.debug("Finish distributed scheduled job: {} durationMs={}", jobName, durationMs);
        }
    }

    private void validate(String jobName, Runnable action) {
        if (jobName == null || jobName.isBlank()) {
            throw new IllegalArgumentException("jobName must not be blank");
        }
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }
    }

    private boolean isRedisMode() {
        return "redis".equalsIgnoreCase(coordinatorMode == null ? "" : coordinatorMode.trim());
    }

    String buildLockKey(String jobName) {
        return (lockKeyPrefix == null || lockKeyPrefix.isBlank()
                ? "scheduler:lock:"
                : lockKeyPrefix) + jobName;
    }

    boolean isRedisModeConfigured() {
        return isRedisMode();
    }

    String configuredMode() {
        return coordinatorMode == null ? "" : coordinatorMode.trim();
    }

    String lockKeyPrefix() {
        return lockKeyPrefix == null || lockKeyPrefix.isBlank() ? "scheduler:lock:" : lockKeyPrefix;
    }

    long redisLockTtlMs() {
        return redisLockTtlMs;
    }

    long redisLockRenewIntervalMs() {
        return normalizedRenewIntervalMs();
    }

    boolean executionGuardEnabled() {
        return executionGuardEnabled;
    }

    String executionGuardKeyPrefix() {
        return executionGuardKeyPrefix == null || executionGuardKeyPrefix.isBlank()
                ? "scheduler:guard:"
                : executionGuardKeyPrefix;
    }

    long executionGuardDefaultWindowMs() {
        return Math.max(executionGuardDefaultWindowMs, 1L);
    }

    boolean interruptOnOwnershipLost() {
        return interruptOnOwnershipLost;
    }

    long executionGuardWindowMs(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return executionGuardDefaultWindowMs();
        }
        String config = executionGuardWindowsConfig;
        if (config != null) {
            for (String entry : config.split(",")) {
                String candidate = entry == null ? "" : entry.trim();
                if (candidate.isBlank()) {
                    continue;
                }
                int idx = candidate.indexOf('=');
                if (idx <= 0 || idx == candidate.length() - 1) {
                    continue;
                }
                String name = candidate.substring(0, idx).trim();
                if (!jobName.equals(name)) {
                    continue;
                }
                try {
                    return Math.max(Long.parseLong(candidate.substring(idx + 1).trim()), 1L);
                } catch (Exception ignored) {
                    return executionGuardDefaultWindowMs();
                }
            }
        }
        return executionGuardDefaultWindowMs();
    }

    boolean fallbackLocalOnError() {
        return fallbackLocalOnError;
    }

    String instanceId() {
        return instanceId;
    }

    long lastFallbackAtMs() {
        return lastFallbackAtMs.get();
    }

    long fallbackCount() {
        return fallbackCount.get();
    }

    boolean redisRecoveredSinceLastFallback() {
        long lastFallback = lastFallbackAtMs.get();
        return lastFallback <= 0L || lastRedisAccessSuccessAtMs.get() >= lastFallback;
    }

    void recordRedisAccessSuccess() {
        lastRedisAccessSuccessAtMs.set(System.currentTimeMillis());
    }

    String lastFallbackReason() {
        return lastFallbackReason.get();
    }

    String lastFallbackJobName() {
        return lastFallbackJobName.get();
    }

    long lastExecutionGuardSkipAtMs() {
        return lastExecutionGuardSkipAtMs.get();
    }

    long executionGuardSkipCount() {
        return executionGuardSkipCount.get();
    }

    String lastExecutionGuardSkipJobName() {
        return lastExecutionGuardSkipJobName.get();
    }

    Map<String, DistributedJobSnapshot> snapshotActiveJobs() {
        long now = System.currentTimeMillis();
        Map<String, DistributedJobSnapshot> snapshots = new LinkedHashMap<>();
        activeDistributedJobs.forEach((jobName, execution) -> snapshots.put(jobName, execution.snapshot(now)));
        return Map.copyOf(snapshots);
    }

    static LockPayload parseLockValue(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String[] parts = value.split("\\Q" + LOCK_VALUE_SEPARATOR + "\\E", 3);
        if (parts.length != 3 || parts[0].isBlank() || parts[2].isBlank()) {
            return null;
        }
        try {
            return new LockPayload(parts[0], Long.parseLong(parts[1]), parts[2]);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String buildLockValue(long acquiredAtMs) {
        return instanceId + LOCK_VALUE_SEPARATOR + acquiredAtMs + LOCK_VALUE_SEPARATOR + UUID.randomUUID();
    }

    private boolean tryAcquireExecutionGuard(String jobName, String token, String runId) {
        if (!executionGuardEnabled) {
            return true;
        }
        String guardKey = executionGuardKeyPrefix() + jobName;
        long guardWindowMs = executionGuardWindowMs(jobName);
        try {
            Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(
                    guardKey,
                    token,
                    Duration.ofMillis(guardWindowMs));
            if (Boolean.TRUE.equals(acquired)) {
                recordRedisAccessSuccess();
                return true;
            }
            recordRedisAccessSuccess();
            recordExecutionGuardSkip(jobName);
            // guard window skip 是正常的去重保护（尤其单实例高频调度），非异常。
            // 降为 DEBUG，避免刷屏；真正的争抢异常由下方 catch 的 WARN 暴露。
            log.debug("Skip scheduled job because execution guard window is still active: jobName={} runId={} guardWindowMs={}",
                    jobName, runId, guardWindowMs);
            return false;
        } catch (Exception ex) {
            log.warn("Execution guard unavailable, continue with distributed lock only: jobName={} error={}",
                    jobName, ex.getClass().getSimpleName());
            return true;
        }
    }

    private long normalizedRenewIntervalMs() {
        if (redisLockTtlMs <= 1L) {
            return 1L;
        }
        long configured = redisLockRenewIntervalMs;
        if (configured > 0L && configured < redisLockTtlMs) {
            return configured;
        }
        return Math.max(redisLockTtlMs / 3L, 1L);
    }

    private RenewalHandle startLockRenewal(
            String jobName,
            String lockKey,
            String token,
            ActiveDistributedJobExecution execution) {
        long renewIntervalMs = execution.renewIntervalMs();
        if (renewIntervalMs <= 0L) {
            return null;
        }

        AtomicBoolean active = new AtomicBoolean(true);
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(new RenewalThreadFactory(jobName));
        ScheduledFuture<?> future = executor.scheduleWithFixedDelay(() -> {
            if (!active.get()) {
                return;
            }
            execution.recordRenewAttempt();
            try {
                Long renewed = stringRedisTemplate.execute(
                        RENEW_LOCK_SCRIPT,
                        List.of(lockKey),
                        token,
                        String.valueOf(redisLockTtlMs));
                if (Long.valueOf(1L).equals(renewed)) {
                    recordRedisAccessSuccess();
                    execution.recordRenewSuccess();
                    return;
                }
                String reason = "renew-script-return=" + renewed;
                execution.recordOwnershipLost(reason);
                if (interruptOnOwnershipLost) {
                    execution.requestInterrupt(reason);
                }
                active.set(false);
                log.error("Distributed scheduled-job lock ownership lost: jobName={} key={}", jobName, lockKey);
            } catch (Exception ex) {
                execution.recordRenewFailure(FailureReason.LOCK_RENEWAL_FAILED.name());
                log.warn("Failed to renew distributed scheduled-job lock: jobName={} key={} error={}",
                        jobName, lockKey, ex.getClass().getSimpleName());
            }
        }, renewIntervalMs, renewIntervalMs, TimeUnit.MILLISECONDS);
        return new RenewalHandle(executor, future, active);
    }

    private void stopLockRenewal(RenewalHandle renewalHandle) {
        if (renewalHandle == null) {
            return;
        }
        renewalHandle.active().set(false);
        renewalHandle.future().cancel(true);
        renewalHandle.executor().shutdownNow();
    }

    private void recordFallback(String jobName, Exception ex) {
        lastFallbackAtMs.set(System.currentTimeMillis());
        fallbackCount.incrementAndGet();
        lastFallbackReason.set(ex == null ? "" : FailureReason.REDIS_UNAVAILABLE.name());
        lastFallbackJobName.set(jobName == null ? "" : jobName);
    }

    private void recordExecutionGuardSkip(String jobName) {
        lastExecutionGuardSkipAtMs.set(System.currentTimeMillis());
        executionGuardSkipCount.incrementAndGet();
        lastExecutionGuardSkipJobName.set(jobName == null ? "" : jobName);
    }

    private void tryRelease(String lockKey, String token, String jobName) {
        try {
            stringRedisTemplate.execute(RELEASE_LOCK_SCRIPT, List.of(lockKey), token);
            recordRedisAccessSuccess();
        } catch (Exception ex) {
            log.warn("Failed to release distributed scheduled-job lock: jobName={} key={} error={}",
                    jobName, lockKey, ex.getClass().getSimpleName());
        }
    }

    record LockPayload(
            String instanceId,
            long acquiredAtMs,
            String runId
    ) {}

    record DistributedJobSnapshot(
            String jobName,
            String lockKey,
            String ownerInstanceId,
            String runId,
            long acquiredAtMs,
            long ageMs,
            long renewIntervalMs,
            long lockTtlMs,
            long lastRenewAttemptAtMs,
            long lastRenewSuccessAtMs,
            int renewFailureCount,
            String lastRenewFailureReason,
            boolean ownerLost,
            long lostOwnershipAtMs,
            boolean interruptRequested,
            long interruptRequestedAtMs,
            String interruptRequestReason,
            String runnerThreadName
    ) {}

    private record RenewalHandle(
            ScheduledExecutorService executor,
            ScheduledFuture<?> future,
            AtomicBoolean active
    ) {}

    private static final class RenewalThreadFactory implements ThreadFactory {
        private final String jobName;

        private RenewalThreadFactory(String jobName) {
            this.jobName = jobName == null ? "job" : jobName.replaceAll("[^a-zA-Z0-9._-]", "-");
        }

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "scheduler-lock-renew-" + jobName);
            thread.setDaemon(true);
            return thread;
        }
    }

    private static final class ActiveDistributedJobExecution {
        private final String jobName;
        private final String lockKey;
        private final String ownerInstanceId;
        private final String runId;
        private final long acquiredAtMs;
        private final long renewIntervalMs;
        private final long lockTtlMs;
        private final Thread runnerThread;
        private final AtomicLong lastRenewAttemptAtMs = new AtomicLong(0L);
        private final AtomicLong lastRenewSuccessAtMs = new AtomicLong(0L);
        private final AtomicInteger renewFailureCount = new AtomicInteger(0);
        private final AtomicReference<String> lastRenewFailureReason = new AtomicReference<>("");
        private final AtomicBoolean ownerLost = new AtomicBoolean(false);
        private final AtomicLong lostOwnershipAtMs = new AtomicLong(0L);
        private final AtomicBoolean interruptRequested = new AtomicBoolean(false);
        private final AtomicLong interruptRequestedAtMs = new AtomicLong(0L);
        private final AtomicReference<String> interruptRequestReason = new AtomicReference<>("");

        private ActiveDistributedJobExecution(
                String jobName,
                String lockKey,
                String ownerInstanceId,
                String runId,
                long acquiredAtMs,
                long renewIntervalMs,
                long lockTtlMs,
                Thread runnerThread) {
            this.jobName = jobName;
            this.lockKey = lockKey;
            this.ownerInstanceId = ownerInstanceId;
            this.runId = runId;
            this.acquiredAtMs = acquiredAtMs;
            this.renewIntervalMs = renewIntervalMs;
            this.lockTtlMs = lockTtlMs;
            this.runnerThread = runnerThread;
            this.lastRenewSuccessAtMs.set(acquiredAtMs);
        }

        private long renewIntervalMs() {
            return renewIntervalMs;
        }

        private void recordRenewAttempt() {
            lastRenewAttemptAtMs.set(System.currentTimeMillis());
        }

        private void recordRenewSuccess() {
            lastRenewSuccessAtMs.set(System.currentTimeMillis());
            lastRenewFailureReason.set("");
        }

        private void recordRenewFailure(String reason) {
            renewFailureCount.incrementAndGet();
            lastRenewFailureReason.set(reason == null ? "" : reason);
        }

        private void recordOwnershipLost(String reason) {
            ownerLost.set(true);
            lostOwnershipAtMs.set(System.currentTimeMillis());
            renewFailureCount.incrementAndGet();
            lastRenewFailureReason.set(reason == null ? "ownership-lost" : reason);
        }

        private void requestInterrupt(String reason) {
            interruptRequested.set(true);
            interruptRequestedAtMs.set(System.currentTimeMillis());
            interruptRequestReason.set(reason == null ? "ownership-lost" : reason);
            if (runnerThread != null && runnerThread.isAlive()) {
                runnerThread.interrupt();
            }
        }

        private DistributedJobSnapshot snapshot(long now) {
            return new DistributedJobSnapshot(
                    jobName,
                    lockKey,
                    ownerInstanceId,
                    runId,
                    acquiredAtMs,
                    Math.max(now - acquiredAtMs, 0L),
                    renewIntervalMs,
                    lockTtlMs,
                    lastRenewAttemptAtMs.get(),
                    lastRenewSuccessAtMs.get(),
                    renewFailureCount.get(),
                    lastRenewFailureReason.get(),
                    ownerLost.get(),
                    lostOwnershipAtMs.get(),
                    interruptRequested.get(),
                    interruptRequestedAtMs.get(),
                    interruptRequestReason.get(),
                    runnerThread == null ? "" : runnerThread.getName()
            );
        }
    }
}
