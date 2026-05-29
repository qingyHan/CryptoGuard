package com.crypto.collector.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 分布式锁主备选举协调器
 * <p>
 * 专门承担 Redis 锁的定时抢占、续约、主备角色状态流转，并通过监听器回调驱动采集运行时。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
@Slf4j
@Component
public class CollectorLeadershipCoordinator {

    private final StringRedisTemplate stringRedisTemplate;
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
        this.stringRedisTemplate = stringRedisTemplate;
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
        if (!leadershipEnabled || stringRedisTemplate == null) {
            String reason = !leadershipEnabled ? "leadership-disabled" : "stringRedisTemplate-missing";
            if (leadershipEnabled && stringRedisTemplate == null) {
                log.warn("Collector leadership requested but StringRedisTemplate is unavailable, fallback to standalone runtime");
            }
            leadershipActive.set(true);
            leadershipLockToken = "";
            observeLeadershipToken(leadershipLease().buildToken(System.currentTimeMillis(), System.currentTimeMillis()));
            updateLeadershipStatus("STANDALONE", reason);
            notifyStatusChanged();
            if (listener != null) {
                listener.onLeadershipAcquired(reason);
            }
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
        if (!leadershipEnabled || stringRedisTemplate == null) {
            if (leadershipActive.compareAndSet(false, true)) {
                updateLeadershipStatus("STANDALONE", "fallback");
                notifyStatusChanged();
                if (listener != null) {
                    listener.onLeadershipAcquired("standalone");
                }
            }
            return;
        }
        if (leadershipActive.get()) {
            if (renewLeadershipLease()) {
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
            leadershipActive.set(false);
            leadershipLockToken = "";
            observeCurrentLeadershipLock();
            updateLeadershipStatus("STANDBY", "ownership-lost");
            notifyStatusChanged();
            if (listener != null) {
                listener.onLeadershipLost("ownership-lost");
            }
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
        observeCurrentLeadershipLock();
        updateLeadershipStatus("STANDBY", "lock-held-by-peer");
        notifyStatusChanged();
    }

    private boolean tryAcquireLeadership() {
        try {
            long now = System.currentTimeMillis();
            CollectorLeadershipLease lease = leadershipLease();
            String token = lease.buildToken(now, now);
            if (!lease.tryAcquire(token)) {
                return false;
            }
            leadershipActive.set(true);
            leadershipLockToken = token;
            leadershipLastRenewAtMs.set(now);
            observeLeadershipToken(token);
            updateLeadershipStatus("LEADER", "acquired");
            notifyStatusChanged();
            return true;
        } catch (Exception ex) {
            updateLeadershipStatus("DEGRADED", "acquire-failed");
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
            leadershipLockToken = renewedToken;
            leadershipLastRenewAtMs.set(now);
            observeLeadershipToken(renewedToken);
            updateLeadershipStatus("LEADER", "renewed");
            notifyStatusChanged();
            return true;
        } catch (Exception ex) {
            updateLeadershipStatus("DEGRADED", "renew-failed");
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
                    leadershipActive.get(),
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
        return Math.max(1_000L, interval);
    }

    // Getters for status querying
    public boolean isLeadershipActive() { return leadershipActive.get(); }
    public String getLeadershipStatus() { return leadershipStatus.get(); }
    public String getLeadershipReason() { return leadershipReason.get(); }
    public String getObservedLeaderInstanceId() { return observedLeaderInstanceId.get(); }
    public String getObservedLeaderRunId() { return observedLeaderRunId.get(); }
    public long getLeadershipLastRenewAtMs() { return leadershipLastRenewAtMs.get(); }
    public long getLeadershipLastTransitionAtMs() { return leadershipLastTransitionAtMs.get(); }
    public String getLeadershipInstanceId() { return leadershipInstanceId; }
    public String getLeadershipRunId() { return leadershipRunId; }
    public boolean isLeadershipEnabled() { return leadershipEnabled; }
}
