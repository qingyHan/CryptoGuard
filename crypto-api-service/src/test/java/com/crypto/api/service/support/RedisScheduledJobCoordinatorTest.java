package com.crypto.api.service.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisScheduledJobCoordinatorTest {

    @SuppressWarnings("unchecked")
    @Test
    void runShouldAcquireRedisLockAndReleaseAfterSuccess() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-a"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(900_000L))))
                .thenReturn(true);

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(coordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", false);

        AtomicInteger executed = new AtomicInteger();
        Assertions.assertTrue(coordinator.run("job-a", executed::incrementAndGet));

        Assertions.assertEquals(1, executed.get());
        verify(redisTemplate).execute(
                ArgumentMatchers.any(),
                ArgumentMatchers.eq(List.of("scheduler:lock:job-a")),
                ArgumentMatchers.anyString());
        verify(localCoordinator, never()).run(ArgumentMatchers.anyString(), ArgumentMatchers.any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void runShouldSkipWhenRedisLockAlreadyHeld() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-b"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(900_000L))))
                .thenReturn(false);

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", false);

        Assertions.assertFalse(coordinator.run("job-b", () -> Assertions.fail("should skip")));
        verify(redisTemplate, never()).execute(ArgumentMatchers.any(), ArgumentMatchers.anyList(), ArgumentMatchers.anyString());
        verify(localCoordinator, never()).run(ArgumentMatchers.anyString(), ArgumentMatchers.any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void runShouldFallbackToLocalWhenRedisUnavailable() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-c"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(900_000L))))
                .thenThrow(new IllegalStateException("redis down"));
        when(localCoordinator.run(ArgumentMatchers.eq("job-c"), ArgumentMatchers.any())).thenAnswer(invocation -> {
            Runnable action = invocation.getArgument(1);
            action.run();
            return true;
        });

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(coordinator, "fallbackLocalOnError", true);
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", false);

        AtomicInteger executed = new AtomicInteger();
        Assertions.assertTrue(coordinator.run("job-c", executed::incrementAndGet));
        Assertions.assertEquals(1, executed.get());
        verify(localCoordinator).run(ArgumentMatchers.eq("job-c"), ArgumentMatchers.any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void runShouldRenewLockForLongRunningTask() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-renew"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(60L))))
                .thenReturn(true);
        CountDownLatch renewed = new CountDownLatch(1);
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-renew")), ArgumentMatchers.anyString(), ArgumentMatchers.eq("60")))
                .thenAnswer(invocation -> {
                    renewed.countDown();
                    return 1L;
                });
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-renew")), ArgumentMatchers.anyString()))
                .thenReturn(1L);

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 60L);
        ReflectionTestUtils.setField(coordinator, "redisLockRenewIntervalMs", 10L);
        ReflectionTestUtils.setField(coordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", false);
        ReflectionTestUtils.setField(coordinator, "interruptOnOwnershipLost", false);
        ReflectionTestUtils.setField(coordinator, "interruptOnOwnershipLost", false);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> future = executorService.submit(() -> coordinator.run("job-renew", () -> {
                started.countDown();
                try {
                    release.await(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            Assertions.assertTrue(started.await(1, TimeUnit.SECONDS));
            waitUntil(() -> {
                RedisScheduledJobCoordinator.DistributedJobSnapshot snapshot =
                        coordinator.snapshotActiveJobs().get("job-renew");
                return snapshot != null && snapshot.lastRenewSuccessAtMs() > snapshot.acquiredAtMs();
            }, 1_000L);
            Assertions.assertTrue(renewed.await(1, TimeUnit.SECONDS));

            RedisScheduledJobCoordinator.DistributedJobSnapshot snapshot =
                    coordinator.snapshotActiveJobs().get("job-renew");
            Assertions.assertNotNull(snapshot);
            Assertions.assertTrue(snapshot.lastRenewAttemptAtMs() > 0L);
            Assertions.assertTrue(snapshot.lastRenewSuccessAtMs() > snapshot.acquiredAtMs());
            Assertions.assertEquals(0, snapshot.renewFailureCount());
            Assertions.assertFalse(snapshot.ownerLost());

            release.countDown();
            Assertions.assertTrue(future.get(1, TimeUnit.SECONDS));
            verify(redisTemplate, atLeastOnce()).execute(
                    any(),
                    ArgumentMatchers.eq(List.of("scheduler:lock:job-renew")),
                    ArgumentMatchers.anyString(),
                    ArgumentMatchers.eq("60"));
        } finally {
            executorService.shutdownNow();
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void runShouldMarkOwnershipLostWhenRenewScriptFails() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-lost"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(60L))))
                .thenReturn(true);
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-lost")), ArgumentMatchers.anyString(), ArgumentMatchers.eq("60")))
                .thenReturn(0L);
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-lost")), ArgumentMatchers.anyString()))
                .thenReturn(0L);

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 60L);
        ReflectionTestUtils.setField(coordinator, "redisLockRenewIntervalMs", 10L);
        ReflectionTestUtils.setField(coordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", false);
        ReflectionTestUtils.setField(coordinator, "interruptOnOwnershipLost", false);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> future = executorService.submit(() -> coordinator.run("job-lost", () -> {
                started.countDown();
                try {
                    release.await(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            Assertions.assertTrue(started.await(1, TimeUnit.SECONDS));
            waitUntil(() -> {
                RedisScheduledJobCoordinator.DistributedJobSnapshot snapshot =
                        coordinator.snapshotActiveJobs().get("job-lost");
                return snapshot != null && snapshot.ownerLost();
            }, 1_000L);

            RedisScheduledJobCoordinator.DistributedJobSnapshot snapshot =
                    coordinator.snapshotActiveJobs().get("job-lost");
            Assertions.assertNotNull(snapshot);
            Assertions.assertTrue(snapshot.ownerLost());
            Assertions.assertTrue(snapshot.renewFailureCount() > 0);

            release.countDown();
            Assertions.assertTrue(future.get(1, TimeUnit.SECONDS));
        } finally {
            executorService.shutdownNow();
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void runShouldInterruptWorkerWhenOwnershipIsLost() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-interrupt"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(60L))))
                .thenReturn(true);
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-interrupt")), ArgumentMatchers.anyString(), ArgumentMatchers.eq("60")))
                .thenReturn(0L);
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-interrupt")), ArgumentMatchers.anyString()))
                .thenReturn(0L);

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 60L);
        ReflectionTestUtils.setField(coordinator, "redisLockRenewIntervalMs", 10L);
        ReflectionTestUtils.setField(coordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", false);
        ReflectionTestUtils.setField(coordinator, "interruptOnOwnershipLost", true);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> future = executorService.submit(() -> coordinator.run("job-interrupt", () -> {
                started.countDown();
                try {
                    Thread.sleep(1_000L);
                } catch (InterruptedException e) {
                    interrupted.countDown();
                    try {
                        finish.await(1, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    Thread.currentThread().interrupt();
                }
            }));
            Assertions.assertTrue(started.await(1, TimeUnit.SECONDS));
            Assertions.assertTrue(interrupted.await(1, TimeUnit.SECONDS));
            waitUntil(() -> {
                RedisScheduledJobCoordinator.DistributedJobSnapshot snapshot =
                        coordinator.snapshotActiveJobs().get("job-interrupt");
                return snapshot != null && snapshot.ownerLost() && snapshot.interruptRequested();
            }, 1_000L);

            RedisScheduledJobCoordinator.DistributedJobSnapshot snapshot =
                    coordinator.snapshotActiveJobs().get("job-interrupt");
            Assertions.assertNotNull(snapshot);
            Assertions.assertTrue(snapshot.ownerLost());
            Assertions.assertTrue(snapshot.interruptRequested());
            Assertions.assertTrue(snapshot.interruptRequestedAtMs() > 0L);
            Assertions.assertEquals("renew-script-return=0", snapshot.interruptRequestReason());

            finish.countDown();
            Assertions.assertTrue(future.get(1, TimeUnit.SECONDS));
        } finally {
            executorService.shutdownNow();
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void runShouldSkipWhenExecutionGuardWindowIsStillActive() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        LocalScheduledJobCoordinator localCoordinator = mock(LocalScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:lock:job-guard"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(900_000L))))
                .thenReturn(true);
        when(valueOperations.setIfAbsent(
                ArgumentMatchers.eq("scheduler:guard:job-guard"),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.eq(Duration.ofMillis(5_000L))))
                .thenReturn(false);
        when(redisTemplate.execute(any(), ArgumentMatchers.eq(List.of("scheduler:lock:job-guard")), ArgumentMatchers.anyString()))
                .thenReturn(1L);

        RedisScheduledJobCoordinator coordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(coordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(coordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(coordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(coordinator, "executionGuardEnabled", true);
        ReflectionTestUtils.setField(coordinator, "executionGuardKeyPrefix", "scheduler:guard:");
        ReflectionTestUtils.setField(coordinator, "executionGuardDefaultWindowMs", 5_000L);
        ReflectionTestUtils.setField(coordinator, "executionGuardWindowsConfig", "job-guard=5000");

        Assertions.assertFalse(coordinator.run("job-guard", () -> Assertions.fail("should be skipped by execution guard")));
        Assertions.assertEquals("job-guard", coordinator.lastExecutionGuardSkipJobName());
        Assertions.assertTrue(coordinator.lastExecutionGuardSkipAtMs() > 0L);
        Assertions.assertEquals(1L, coordinator.executionGuardSkipCount());
        verify(redisTemplate).execute(
                any(),
                ArgumentMatchers.eq(List.of("scheduler:lock:job-guard")),
                ArgumentMatchers.anyString());
        verify(localCoordinator, never()).run(ArgumentMatchers.anyString(), ArgumentMatchers.any());
    }

    private void waitUntil(Check condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.eval()) {
                return;
            }
            Thread.sleep(10L);
        }
        Assertions.fail("condition not met within " + timeoutMs + "ms");
    }

    @FunctionalInterface
    private interface Check {
        boolean eval() throws Exception;
    }
}
