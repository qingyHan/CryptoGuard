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
}
