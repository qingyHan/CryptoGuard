package com.crypto.collector.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CollectorLeadershipCoordinatorTest {

    @Test
    void acquireResponseAfterShutdownMustNotReactivateOrOverwriteShutdownState() {
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(call -> {
            coordinator.stop("shutdown");
            return true;
        });
        coordinator.reconcileLeadershipOnce();
        Assertions.assertFalse(coordinator.isLeadershipActive());
        Assertions.assertEquals("SHUTDOWN", coordinator.getLeadershipStatus());
        coordinator.start();
        Assertions.assertFalse(coordinator.isLeadershipActive());
    }

    @Test
    void leaseExpiryMustFenceWithoutWaitingForCoordinatorLoop() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        coordinator.reconcileLeadershipOnce();
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(29));
        Assertions.assertTrue(coordinator.isLeadershipActive());
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(30));
        Assertions.assertFalse(coordinator.isLeadershipActive());
        coordinator.reconcileLeadershipOnce();
        Assertions.assertEquals("STANDBY", coordinator.getLeadershipStatus());
    }

    @Test
    void lateAcquireResponseMustNotGrantFreshThirtySeconds() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(call -> {
            clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(31));
            return true;
        });
        coordinator.reconcileLeadershipOnce();
        Assertions.assertFalse(coordinator.isLeadershipActive());
        Assertions.assertEquals(0L, coordinator.getLeadershipLastRenewAtMs());
    }

    @Test
    void blockedRenewalMustFenceAtOldDeadlineAndRejectLateSuccess() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        coordinator.reconcileLeadershipOnce();
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(), any(), any(), any())).thenAnswer(call -> {
            clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(31));
            Assertions.assertFalse(coordinator.isLeadershipActive(), "续租尚未返回也必须按旧截止时间隔离");
            return 1L;
        });
        coordinator.reconcileLeadershipOnce();
        Assertions.assertFalse(coordinator.isLeadershipActive());
        Assertions.assertEquals("STANDBY", coordinator.getLeadershipStatus());
    }

    @Test
    void timelyRenewalExtendsFromRequestStartNotResponseArrival() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        coordinator.reconcileLeadershipOnce();
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(), any(), any(), any())).thenAnswer(call -> {
            clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(12));
            return 1L;
        });
        coordinator.reconcileLeadershipOnce();
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(39));
        Assertions.assertTrue(coordinator.isLeadershipActive());
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(40));
        Assertions.assertFalse(coordinator.isLeadershipActive());
    }

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> stringValueOperations;

    private CollectorLeadershipCoordinator coordinator;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate);
    }

    @Test
    void testStandaloneModeWhenDisabled() {
        coordinator.configure(false, "lock-key", 30000, 10000, 5000, "instance-a");
        AtomicBoolean acquired = new AtomicBoolean(false);
        coordinator.registerListener(new LeadershipListener() {
            @Override
            public void onLeadershipAcquired(String reason) {
                acquired.set(true);
            }
            @Override
            public void onLeadershipLost(String reason) {}
            @Override
            public void onLeadershipStatusChanged(String status, String reason, boolean active,
                                                  String observedLeaderInstanceId, String observedLeaderRunId,
                                                  long lastRenewAtMs, long lastTransitionAtMs) {}
        });

        coordinator.start();
        Assertions.assertTrue(coordinator.isLeadershipActive());
        Assertions.assertEquals("STANDALONE", coordinator.getLeadershipStatus());
        Assertions.assertTrue(acquired.get());
    }

    @Test
    void enabledLeadershipWithoutRedisShouldRemainFenced() {
        CollectorLeadershipCoordinator unavailable = new CollectorLeadershipCoordinator(null);
        unavailable.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");

        unavailable.start();

        Assertions.assertFalse(unavailable.isLeadershipActive());
        Assertions.assertEquals("STANDBY", unavailable.getLeadershipStatus());
        Assertions.assertEquals("stringRedisTemplate-missing", unavailable.getLeadershipReason());
    }

    @Test
    void testTryAcquireSuccess() {
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        coordinator.reconcileLeadershipOnce();

        Assertions.assertTrue(coordinator.isLeadershipActive());
        Assertions.assertEquals("LEADER", coordinator.getLeadershipStatus());
        Assertions.assertEquals("instance-a", coordinator.getObservedLeaderInstanceId());
    }

    @Test
    void testTryAcquireFailureObservePeer() {
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        when(stringValueOperations.get("lock-key")).thenReturn("peer-node|peer-run|1000|2000");

        coordinator.reconcileLeadershipOnce();

        Assertions.assertFalse(coordinator.isLeadershipActive());
        Assertions.assertEquals("STANDBY", coordinator.getLeadershipStatus());
        Assertions.assertEquals("peer-node", coordinator.getObservedLeaderInstanceId());
    }

    @Test
    void testRenewSuccess() {
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        coordinator.reconcileLeadershipOnce(); // Acquire
        Assertions.assertTrue(coordinator.isLeadershipActive());

        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(),
                any(),
                any(),
                any())).thenReturn(1L); // Lua renew success

        coordinator.reconcileLeadershipOnce(); // Renew
        Assertions.assertTrue(coordinator.isLeadershipActive());
        Assertions.assertEquals("LEADER", coordinator.getLeadershipStatus());
    }

    @Test
    void testRenewFailureObservePeer() {
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        coordinator.reconcileLeadershipOnce(); // Acquire
        Assertions.assertTrue(coordinator.isLeadershipActive());

        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(),
                any(),
                any(),
                any())).thenReturn(0L); // Lua renew fails
        when(stringValueOperations.get("lock-key")).thenReturn("peer-node|peer-run|1000|2000");

        AtomicBoolean lostCalled = new AtomicBoolean(false);
        coordinator.registerListener(new LeadershipListener() {
            @Override
            public void onLeadershipAcquired(String reason) {}
            @Override
            public void onLeadershipLost(String reason) {
                lostCalled.set(true);
            }
            @Override
            public void onLeadershipStatusChanged(String status, String reason, boolean active,
                                                  String observedLeaderInstanceId, String observedLeaderRunId,
                                                  long lastRenewAtMs, long lastTransitionAtMs) {}
        });

        coordinator.reconcileLeadershipOnce(); // Renew fails
        Assertions.assertFalse(coordinator.isLeadershipActive());
        Assertions.assertTrue(lostCalled.get());
        Assertions.assertEquals("peer-node", coordinator.getObservedLeaderInstanceId());
    }

    /**
     * N-03：续约请求失败（Redis 不可达）时所有权未知，不能据此判定已失去主节点。
     * 本地租约截止时间以续约请求发出时刻为起点（保守早于 Redis 端过期），在截止前留出安全余量，
     * 余量内继续采集并尽快重试；超过余量才隔离。Redis 明确返回「不是你的锁」时仍立即隔离
     * （见 testRenewFailureObservePeer）。
     */
    @Test
    void unreachableRedisWithinLeaseKeepsLeadershipAndRetriesSoon() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        coordinator.reconcileLeadershipOnce();
        AtomicBoolean lostCalled = new AtomicBoolean(false);
        coordinator.registerListener(lostRecorder(lostCalled));
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(),
                any(), any(), any())).thenThrow(new IllegalStateException("redis unavailable"));

        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
        coordinator.reconcileLeadershipOnce();

        Assertions.assertTrue(coordinator.isLeadershipActive());
        Assertions.assertFalse(lostCalled.get());
        Assertions.assertEquals("DEGRADED", coordinator.getLeadershipStatus());
        Assertions.assertTrue(coordinator.currentLeadershipPollIntervalMs() <= 2_000L,
                "续约失败后应尽快重试，而不是等满续约周期");
    }

    @Test
    void unreachableRedisPastSafetyMarginFencesBeforeRemoteExpiry() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        coordinator.reconcileLeadershipOnce();
        AtomicBoolean lostCalled = new AtomicBoolean(false);
        coordinator.registerListener(lostRecorder(lostCalled));
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(),
                any(), any(), any())).thenThrow(new IllegalStateException("redis unavailable"));
        when(stringValueOperations.get("lock-key")).thenAnswer(call -> {
            Assertions.assertFalse(coordinator.isLeadershipActive(), "查询远端持有者前必须先隔离写入");
            throw new IllegalStateException("redis unavailable");
        });

        // TTL 30s、安全余量 3s：27s 时仍无法续约即隔离，早于 Redis 端可能的过期时刻。
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(27));
        coordinator.reconcileLeadershipOnce();

        Assertions.assertFalse(coordinator.isLeadershipActive());
        Assertions.assertTrue(lostCalled.get());
        Assertions.assertEquals("STANDBY", coordinator.getLeadershipStatus());
        Assertions.assertEquals("ownership-lost", coordinator.getLeadershipReason());
    }

    @Test
    void renewalSucceedingAfterTransientFailureRestoresNormalCadence() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        coordinator = new CollectorLeadershipCoordinator(stringRedisTemplate, clock::get);
        coordinator.configure(true, "lock-key", 30000, 10000, 5000, "instance-a");
        when(stringValueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        coordinator.reconcileLeadershipOnce();
        when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<java.util.List<String>>any(),
                any(), any(), any()))
                .thenThrow(new IllegalStateException("redis unavailable"))
                .thenReturn(1L);

        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
        coordinator.reconcileLeadershipOnce();
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(12));
        coordinator.reconcileLeadershipOnce();

        Assertions.assertTrue(coordinator.isLeadershipActive());
        Assertions.assertEquals("LEADER", coordinator.getLeadershipStatus());
        Assertions.assertEquals(10_000L, coordinator.currentLeadershipPollIntervalMs());
        clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(41));
        Assertions.assertTrue(coordinator.isLeadershipActive(), "成功续约从 12s 起重新计算 30s 租约");
    }

    private static LeadershipListener lostRecorder(AtomicBoolean lostCalled) {
        return new LeadershipListener() {
            @Override
            public void onLeadershipAcquired(String reason) {}
            @Override
            public void onLeadershipLost(String reason) {
                lostCalled.set(true);
            }
            @Override
            public void onLeadershipStatusChanged(String status, String reason, boolean active,
                                                  String observedLeaderInstanceId, String observedLeaderRunId,
                                                  long lastRenewAtMs, long lastTransitionAtMs) {}
        };
    }
}
