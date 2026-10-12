package com.crypto.collector.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 分布式锁主备选举协调器
 * <p>
 * 专门承担 Redis 锁的定时抢占、续约、主备角色状态流转，并通过监听器回调驱动采集运行时。
 * </p>
 *
 */
@Slf4j
@Component
public class CollectorLeadershipCoordinator {

    private final StringRedisTemplate stringRedisTemplate;
    private final LongSupplier monotonicClock;
    private volatile long leaseDeadlineNanos;
    private volatile LeadershipListener listener;

    private boolean leadershipEnabled = true;
    private String leadershipLockKey = "control:collector:leadership:lock";
    private long leadershipLockTtlMs = 30_000L;
    private long leadershipLockRenewIntervalMs = 10_000L;
    private long leadershipAcquireIntervalMs = 5_000L;
    private String leadershipInstanceId = "crypto-collector";

    private final AtomicBoolean leadershipActive = new AtomicBoolean(false);
    private final AtomicLong leadershipLastRenewAtMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastTransitionAtMs = new AtomicLong(0L);
    private final AtomicReference<String> leadershipStatus = new AtomicReference<>("STARTING");
    private final AtomicReference<String> leadershipReason = new AtomicReference<>("booting");
    private final AtomicReference<String> observedLeaderInstanceId = new AtomicReference<>("");
    private final AtomicReference<String> observedLeaderRunId = new AtomicReference<>("");
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);

    private final String leadershipRunId = UUID.randomUUID().toString();
    private volatile String leadershipLockToken = "";
    private volatile Thread leadershipCoordinatorThread;

    @Autowired
    public CollectorLeadershipCoordinator(StringRedisTemplate stringRedisTemplate) {
        this(stringRedisTemplate, System::nanoTime);
    }

    CollectorLeadershipCoordinator(StringRedisTemplate stringRedisTemplate, LongSupplier monotonicClock) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.monotonicClock = monotonicClock;
    }

    public void registerListener(LeadershipListener listener) {
        this.listener = listener;
    }

    public void configure(
            boolean leadershipEnabled,
            String leadershipLockKey,
            long leadershipLockTtlMs,
            long leadershipLockRenewIntervalMs,
            long leadershipAcquireIntervalMs,
            String leadershipInstanceId) {
        this.leadershipEnabled = leadershipEnabled;
        if (leadershipLockKey != null && !leadershipLockKey.isBlank()) {
            this.leadershipLockKey = leadershipLockKey;
        }
        this.leadershipLockTtlMs = leadershipLockTtlMs;
        this.leadershipLockRenewIntervalMs = leadershipLockRenewIntervalMs;
        this.leadershipAcquireIntervalMs = leadershipAcquireIntervalMs;
        if (leadershipInstanceId != null && !leadershipInstanceId.isBlank()) {
            this.leadershipInstanceId = leadershipInstanceId;
        }
    }

    public synchronized void start() {
        if (shutdownRequested.get()) return;
        if (!leadershipEnabled) {
            leadershipActive.set(true);
            leadershipLockToken = "";
            observeLeadershipToken(leadershipLease().buildToken(System.currentTimeMillis(), System.currentTimeMillis()));
            updateLeadershipStatus("STANDALONE", "leadership-disabled");
            notifyStatusChanged();
            if (listener != null) {
                listener.onLeadershipAcquired("leadership-disabled");
            }
            return;
        }
        if (stringRedisTemplate == null) {
            leadershipActive.set(false);
            leadershipLockToken = "";
            updateLeadershipStatus("STANDBY", "stringRedisTemplate-missing");
            notifyStatusChanged();
            log.error("Collector leadership is enabled but StringRedisTemplate is unavailable; side effects remain fenced");
            return;
        }
        if (leadershipCoordinatorThread == null) {
            Thread coordinator = new Thread(this::leadershipLoop, "Collector-Leadership-Coordinator");
            coordinator.setDaemon(true);
            leadershipCoordinatorThread = coordinator;
            coordinator.start();
        }
    }

    public synchronized void stop(String reason) {
        shutdownRequested.set(true);
        stopLeadershipCoordinator();
        releaseLeadershipLeaseIfOwned(reason);
        updateLeadershipStatus("SHUTDOWN", reason);
        notifyStatusChanged();
    }

    private void stopLeadershipCoordinator() {
        Thread coordinator = leadershipCoordinatorThread;
        leadershipCoordinatorThread = null;
        if (coordinator != null) {
            coordinator.interrupt();
            if (coordinator != Thread.currentThread()) {
                try {
                    coordinator.join(2_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void leadershipLoop() {
        while (!shutdownRequested.get() && !Thread.currentThread().isInterrupted()) {
            try {
                reconcileLeadershipOnce();
                Thread.sleep(currentLeadershipPollIntervalMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                updateLeadershipStatus("DEGRADED", "leadership-loop-error");
                notifyStatusChanged();
                log.error("Collector leadership loop failed: {}", e.getMessage(), e);
            }
        }
    }

    public void reconcileLeadershipOnce() {
        if (shutdownRequested.get()) {
            return;
        }
        if (!leadershipEnabled) {
            if (leadershipActive.compareAndSet(false, true)) {
                updateLeadershipStatus("STANDALONE", "fallback");
                notifyStatusChanged();
                if (listener != null) {
                    listener.onLeadershipAcquired("standalone");
                }
            }
            return;
        }
        if (stringRedisTemplate == null) {
            leadershipActive.set(false);
            updateLeadershipStatus("STANDBY", "stringRedisTemplate-missing");
            notifyStatusChanged();
            return;
        }
        if (leadershipActive.get()) {
            if (isLeadershipActive() && renewLeadershipLease()) {
                // 续约成功 → 触发心跳自愈钩子（监听器自检运行时是否健康，必要时幂等重启）
                LeadershipListener heartbeatListener = this.listener;
                if (heartbeatListener != null) {
                    try {
                        heartbeatListener.onLeadershipHeartbeat();
                    } catch (RuntimeException ex) {
                        log.warn("Leadership heartbeat self-heal hook failed: {}", ex.getMessage());
                    }
                }
                return;
            }
            if (shutdownRequested.get()) return;
            // 只有 Redis 原子续约成功才能证明当前所有权；任何失败都立即 fencing，
            // 不能用本地时钟推断远端租约仍然有效。
            leadershipActive.set(false);
            leadershipLockToken = "";
            updateLeadershipStatus("STANDBY", "ownership-lost");
            notifyStatusChanged();
            if (listener != null) {
                listener.onLeadershipLost("ownership-lost");
            }
            // 查询其他持有者也可能阻塞；必须先撤销本地写入资格。
            observeCurrentLeadershipLock();
            notifyStatusChanged();
            return;
        }
        if (tryAcquireLeadership()) {
            try {
                if (listener != null) {
                    listener.onLeadershipAcquired("leadership-acquired");
                }
            } catch (RuntimeException ex) {
                if (listener != null) {
                    listener.onLeadershipLost("leadership-start-failed");
                }
                releaseLeadershipLeaseIfOwned("leadership-start-failed");
                throw ex;
            }
            return;
        }
        if (shutdownRequested.get()) return;
        observeCurrentLeadershipLock();
        updateLeadershipStatus("STANDBY", "lock-held-by-peer");
        notifyStatusChanged();
    }

    private boolean tryAcquireLeadership() {
        try {
            long requestStarted = monotonicClock.getAsLong();
            long now = System.currentTimeMillis();
            CollectorLeadershipLease lease = leadershipLease();
            String token = lease.buildToken(now, now);
            if (!lease.tryAcquire(token)) {
                return false;
            }
            long deadline = requestStarted + TimeUnit.MILLISECONDS.toNanos(normalizedLeadershipLockTtlMs());
            if (shutdownRequested.get() || monotonicClock.getAsLong() - deadline >= 0) {
                lease.releaseIfOwned(token);
                return false;
            }
            leadershipLockToken = token;
            leaseDeadlineNanos = deadline;
            leadershipActive.set(true);
            leadershipLastRenewAtMs.set(now);
            observeLeadershipToken(token);
            updateLeadershipStatus("LEADER", "acquired");
            notifyStatusChanged();
            return true;
        } catch (Exception ex) {
            if (!shutdownRequested.get()) updateLeadershipStatus("DEGRADED", "acquire-failed");
            notifyStatusChanged();
            log.warn("Collector leadership acquire failed: {}", ex.getMessage());
            return false;
        }
    }

    private boolean renewLeadershipLease() {
        String currentToken = leadershipLockToken;
        if (currentToken == null || currentToken.isBlank()) {
            return false;
        }
        try {
            long requestStarted = monotonicClock.getAsLong();
            long previousDeadline = leaseDeadlineNanos;
            long now = System.currentTimeMillis();
            CollectorLeadershipLease lease = leadershipLease();
            CollectorLeadershipLease.LeadershipLockPayload currentPayload =
                    CollectorLeadershipLease.parseToken(currentToken);
            String renewedToken = lease.buildToken(
                    currentPayload == null ? now : currentPayload.acquiredAtMs(),
                    now);
            if (!lease.renew(currentToken, renewedToken)) {
                return false;
            }
            long deadline = requestStarted + TimeUnit.MILLISECONDS.toNanos(normalizedLeadershipLockTtlMs());
            long responseAt = monotonicClock.getAsLong();
            // 迟到成功不能复活已经过期的本地授权；重获锁必须走新的所有权代次。
            if (shutdownRequested.get() || responseAt - previousDeadline >= 0 || responseAt - deadline >= 0) {
                leadershipActive.set(false);
                lease.releaseIfOwned(renewedToken);
                return false;
            }
            leadershipLockToken = renewedToken;
            leaseDeadlineNanos = deadline;
            leadershipLastRenewAtMs.set(now);
            observeLeadershipToken(renewedToken);
            updateLeadershipStatus("LEADER", "renewed");
            notifyStatusChanged();
            return true;
        } catch (Exception ex) {
            if (!shutdownRequested.get()) updateLeadershipStatus("DEGRADED", "renew-failed");
            notifyStatusChanged();
            log.warn("Collector leadership renew failed: {}", ex.getMessage());
            return false;
        }
    }

    public void releaseLeadershipLeaseIfOwned(String reason) {
        String token = leadershipLockToken;
        leadershipLockToken = "";
        leadershipActive.set(false);
        if (stringRedisTemplate != null && token != null && !token.isBlank()) {
            try {
                leadershipLease().releaseIfOwned(token);
            } catch (Exception ex) {
                log.warn("Collector leadership release failed: {}", ex.getMessage());
            }
        }
        if (reason != null && !reason.isBlank()) {
            updateLeadershipStatus("STANDBY", reason);
        }
    }

    private void observeCurrentLeadershipLock() {
        if (stringRedisTemplate == null) {
            observedLeaderInstanceId.set("");
            observedLeaderRunId.set("");
            return;
        }
        try {
            observeLeadershipToken(leadershipLease().currentToken());
        } catch (Exception ex) {
            log.debug("Failed to observe collector leadership lock: {}", ex.getMessage());
            observedLeaderInstanceId.set("");
            observedLeaderRunId.set("");
        }
    }

    private void observeLeadershipToken(String token) {
        CollectorLeadershipLease.LeadershipLockPayload payload = CollectorLeadershipLease.parseToken(token);
        if (payload == null) {
            observedLeaderInstanceId.set("");
            observedLeaderRunId.set("");
            return;
        }
        observedLeaderInstanceId.set(payload.instanceId());
        observedLeaderRunId.set(payload.runId());
    }

    private void updateLeadershipStatus(String nextStatus, String reason) {
        String status = nextStatus == null || nextStatus.isBlank() ? "UNKNOWN" : nextStatus.trim().toUpperCase();
        String previous = leadershipStatus.getAndSet(status);
        leadershipReason.set(reason == null ? "" : reason);
        if (!status.equals(previous)) {
            leadershipLastTransitionAtMs.set(System.currentTimeMillis());
        }
    }

    private void notifyStatusChanged() {
        LeadershipListener curListener = this.listener;
        if (curListener != null) {
            curListener.onLeadershipStatusChanged(
                    leadershipStatus.get(),
                    leadershipReason.get(),
                    isLeadershipActive(),
                    observedLeaderInstanceId.get(),
                    observedLeaderRunId.get(),
                    leadershipLastRenewAtMs.get(),
                    leadershipLastTransitionAtMs.get()
            );
        }
    }

    private String effectiveLeadershipLockKey() {
        return leadershipLockKey == null || leadershipLockKey.isBlank()
                ? "control:collector:leadership:lock"
                : leadershipLockKey.trim();
    }

    private long normalizedLeadershipLockTtlMs() {
        return Math.max(10_000L, leadershipLockTtlMs);
    }

    private CollectorLeadershipLease leadershipLease() {
        return new CollectorLeadershipLease(
                stringRedisTemplate,
                effectiveLeadershipLockKey(),
                leadershipInstanceId,
                leadershipRunId,
                normalizedLeadershipLockTtlMs());
    }

    private long currentLeadershipPollIntervalMs() {
        long interval = leadershipActive.get() ? leadershipLockRenewIntervalMs : leadershipAcquireIntervalMs;
        if (leadershipActive.get()) interval = Math.min(interval, normalizedLeadershipLockTtlMs() / 3);
        return Math.max(1_000L, interval);
    }

    // Getters for status querying
    public boolean isLeadershipActive() {
        // 单调时钟只用于保守截止；取得/延长资格仍必须由 Redis 原子操作确认。
        return !shutdownRequested.get() && leadershipActive.get()
                && (!leadershipEnabled || monotonicClock.getAsLong() - leaseDeadlineNanos < 0);
    }
    public String getLeadershipStatus() {
        if (shutdownRequested.get()) return "SHUTDOWN";
        return leadershipEnabled && leadershipActive.get() && !isLeadershipActive()
                ? "STANDBY" : leadershipStatus.get();
    }
    public String getLeadershipReason() {
        return leadershipEnabled && leadershipActive.get() && !isLeadershipActive()
                ? "lease-expired" : leadershipReason.get();
    }
    public String getObservedLeaderInstanceId() { return observedLeaderInstanceId.get(); }
    public String getObservedLeaderRunId() { return observedLeaderRunId.get(); }
    public long getLeadershipLastRenewAtMs() { return leadershipLastRenewAtMs.get(); }
    public long getLeadershipLastTransitionAtMs() { return leadershipLastTransitionAtMs.get(); }
    public String getLeadershipInstanceId() { return leadershipInstanceId; }
    public String getLeadershipRunId() { return leadershipRunId; }
    public boolean isLeadershipEnabled() { return leadershipEnabled; }
}
