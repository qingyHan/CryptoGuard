package com.crypto.api.service.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class SchedulerCoordinatorMonitorServiceTest {

    @Test
    void evaluateShouldReportRedisOwnedLock() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(redisCoordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(redisCoordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(redisCoordinator, "instanceId", "api-1");

        long now = System.currentTimeMillis();
        when(valueOperations.get("scheduler:lock:feature-snapshot-build"))
                .thenReturn("api-2|" + (now - 5_000L) + "|run-1");
        when(redisTemplate.getExpire("scheduler:lock:feature-snapshot-build", TimeUnit.MILLISECONDS))
                .thenReturn(895_000L);

        SchedulerCoordinatorMonitorService service =
                new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
        ReflectionTestUtils.setField(service, "observedJobsConfig", "feature-snapshot-build");
        ReflectionTestUtils.setField(service, "fallbackAlertWindowMs", 300_000L);

        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

        Assertions.assertTrue(snapshot.ready());
        Assertions.assertEquals("REDIS", snapshot.effectiveMode());
        Assertions.assertEquals(1L, snapshot.activeJobCount());
        Assertions.assertEquals("RUNNING", snapshot.jobs().get(0).status());
        Assertions.assertEquals("api-2", snapshot.jobs().get(0).ownerInstanceId());
        Assertions.assertFalse(snapshot.jobs().get(0).ownedByCurrentInstance());
    }

    @Test
    void evaluateShouldReportUnrecoveredRecentLocalFallbackAsDegraded() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("scheduler:lock:strategy-monitor"), anyString(), eq(Duration.ofMillis(900_000L))))
                .thenThrow(new IllegalStateException("redis down"));
        when(valueOperations.get("scheduler:lock:strategy-monitor"))
                .thenThrow(new IllegalStateException("redis still down"));

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(redisCoordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(redisCoordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(redisCoordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(redisCoordinator, "fallbackLocalOnError", true);

        Assertions.assertTrue(redisCoordinator.run("strategy-monitor", () -> { }));

        SchedulerCoordinatorMonitorService service =
                new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
        ReflectionTestUtils.setField(service, "observedJobsConfig", "strategy-monitor");
        ReflectionTestUtils.setField(service, "fallbackAlertWindowMs", 300_000L);

        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

        Assertions.assertFalse(snapshot.ready());
        Assertions.assertEquals("LOCAL_FALLBACK", snapshot.effectiveMode());
        Assertions.assertEquals("strategy-monitor", snapshot.lastFallbackJobName());
        Assertions.assertTrue(snapshot.reasons().stream().anyMatch(reason -> reason.contains("recentLocalFallback")));
    }

    @Test
    void evaluateShouldRecoverRecentFallbackAfterSuccessfulRedisRead() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("scheduler:lock:strategy-monitor"), anyString(), eq(Duration.ofMillis(900_000L))))
                .thenThrow(new IllegalStateException("redis down"));
        when(valueOperations.get("scheduler:lock:strategy-monitor")).thenReturn(null);
        when(redisTemplate.getExpire("scheduler:lock:strategy-monitor", TimeUnit.MILLISECONDS)).thenReturn(-2L);

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(redisCoordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(redisCoordinator, "redisLockTtlMs", 900_000L);
        ReflectionTestUtils.setField(redisCoordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(redisCoordinator, "fallbackLocalOnError", true);

        Assertions.assertTrue(redisCoordinator.run("strategy-monitor", () -> { }));

        SchedulerCoordinatorMonitorService service =
                new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
        ReflectionTestUtils.setField(service, "observedJobsConfig", "strategy-monitor");
        ReflectionTestUtils.setField(service, "fallbackAlertWindowMs", 300_000L);

        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

        Assertions.assertTrue(snapshot.ready());
        Assertions.assertEquals("REDIS", snapshot.effectiveMode());
        Assertions.assertEquals("strategy-monitor", snapshot.lastFallbackJobName());
        Assertions.assertFalse(snapshot.reasons().stream().anyMatch(reason -> reason.contains("recentLocalFallback")));
    }

    @Test
    void evaluateShouldReportLocalModeActiveJob() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "local");
        ReflectionTestUtils.setField(redisCoordinator, "instanceId", "api-1");

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> future = executorService.submit(() -> localCoordinator.run("strategy-monitor", () -> {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            Assertions.assertTrue(started.await(2, TimeUnit.SECONDS));

            SchedulerCoordinatorMonitorService service =
                    new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
            ReflectionTestUtils.setField(service, "observedJobsConfig", "strategy-monitor");

            SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

            Assertions.assertTrue(snapshot.ready());
            Assertions.assertEquals("LOCAL", snapshot.status());
            Assertions.assertEquals("LOCAL_RUNNING", snapshot.jobs().get(0).status());

            release.countDown();
            Assertions.assertTrue(future.get(2, TimeUnit.SECONDS));
        } finally {
            executorService.shutdownNow();
        }
    }

    @Test
    void evaluateShouldDegradeWhenCurrentInstanceLostDistributedLock() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("scheduler:lock:strategy-monitor"), anyString(), eq(Duration.ofMillis(60L))))
                .thenReturn(true);
        when(valueOperations.get("scheduler:lock:strategy-monitor")).thenReturn(null);
        when(redisTemplate.getExpire("scheduler:lock:strategy-monitor", TimeUnit.MILLISECONDS)).thenReturn(-2L);
        when(redisTemplate.execute(any(), eq(List.of("scheduler:lock:strategy-monitor")), anyString(), eq("60")))
                .thenReturn(0L);
        when(redisTemplate.execute(any(), eq(List.of("scheduler:lock:strategy-monitor")), anyString()))
                .thenReturn(0L);

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(redisCoordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(redisCoordinator, "redisLockTtlMs", 60L);
        ReflectionTestUtils.setField(redisCoordinator, "redisLockRenewIntervalMs", 10L);
        ReflectionTestUtils.setField(redisCoordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(redisCoordinator, "executionGuardEnabled", false);
        ReflectionTestUtils.setField(redisCoordinator, "interruptOnOwnershipLost", false);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> future = executorService.submit(() -> redisCoordinator.run("strategy-monitor", () -> {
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
                        redisCoordinator.snapshotActiveJobs().get("strategy-monitor");
                return snapshot != null && snapshot.ownerLost();
            }, 1_000L);

            SchedulerCoordinatorMonitorService service =
                    new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
            ReflectionTestUtils.setField(service, "observedJobsConfig", "strategy-monitor");

            SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

            Assertions.assertFalse(snapshot.ready());
            Assertions.assertEquals("DEGRADED", snapshot.status());
            Assertions.assertEquals("DEGRADED", snapshot.jobs().get(0).status());
            Assertions.assertEquals("redis-orphaned", snapshot.jobs().get(0).lockMode());
            Assertions.assertTrue(snapshot.jobs().get(0).ownerLost());

            release.countDown();
            Assertions.assertTrue(future.get(1, TimeUnit.SECONDS));
        } finally {
            executorService.shutdownNow();
        }
    }

    @Test
    void evaluateShouldRequireExecutionGuardInRedisMode() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(redisCoordinator, "executionGuardEnabled", false);

        SchedulerCoordinatorMonitorService service =
                new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
        ReflectionTestUtils.setField(service, "observedJobsConfig", "feature-snapshot-build");

        SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

        Assertions.assertFalse(snapshot.ready());
        Assertions.assertEquals("DEGRADED", snapshot.status());
        Assertions.assertTrue(snapshot.reasons().contains("executionGuardDisabled"));
    }

    @Test
    void evaluateShouldExposeInterruptRequestWhenOwnershipLost() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("scheduler:lock:strategy-monitor"), anyString(), eq(Duration.ofMillis(60L))))
                .thenReturn(true);
        when(valueOperations.setIfAbsent(eq("scheduler:guard:strategy-monitor"), anyString(), eq(Duration.ofMillis(60_000L))))
                .thenReturn(true);
        when(valueOperations.get("scheduler:lock:strategy-monitor")).thenReturn("api-1|" + System.currentTimeMillis() + "|run-1");
        when(redisTemplate.getExpire("scheduler:lock:strategy-monitor", TimeUnit.MILLISECONDS)).thenReturn(40L);
        when(redisTemplate.execute(any(), eq(List.of("scheduler:lock:strategy-monitor")), anyString(), eq("60")))
                .thenReturn(0L);
        when(redisTemplate.execute(any(), eq(List.of("scheduler:lock:strategy-monitor")), anyString()))
                .thenReturn(0L);

        LocalScheduledJobCoordinator localCoordinator = new LocalScheduledJobCoordinator();
        RedisScheduledJobCoordinator redisCoordinator = new RedisScheduledJobCoordinator(redisTemplate, localCoordinator);
        ReflectionTestUtils.setField(redisCoordinator, "coordinatorMode", "redis");
        ReflectionTestUtils.setField(redisCoordinator, "lockKeyPrefix", "scheduler:lock:");
        ReflectionTestUtils.setField(redisCoordinator, "redisLockTtlMs", 60L);
        ReflectionTestUtils.setField(redisCoordinator, "redisLockRenewIntervalMs", 10L);
        ReflectionTestUtils.setField(redisCoordinator, "instanceId", "api-1");
        ReflectionTestUtils.setField(redisCoordinator, "executionGuardEnabled", true);
        ReflectionTestUtils.setField(redisCoordinator, "interruptOnOwnershipLost", true);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> future = executorService.submit(() -> redisCoordinator.run("strategy-monitor", () -> {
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
                        redisCoordinator.snapshotActiveJobs().get("strategy-monitor");
                return snapshot != null && snapshot.interruptRequested();
            }, 1_000L);

            SchedulerCoordinatorMonitorService service =
                    new SchedulerCoordinatorMonitorService(redisTemplate, redisCoordinator, localCoordinator);
            ReflectionTestUtils.setField(service, "observedJobsConfig", "strategy-monitor");

            SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot snapshot = service.evaluate();

            Assertions.assertFalse(snapshot.ready());
            Assertions.assertTrue(snapshot.interruptOnOwnershipLost());
            Assertions.assertEquals("DEGRADED", snapshot.jobs().get(0).status());
            Assertions.assertTrue(snapshot.jobs().get(0).interruptRequested());
            Assertions.assertTrue(snapshot.jobs().get(0).interruptRequestedAt() > 0L);
            Assertions.assertEquals("owner-lost-interrupt-requested", snapshot.jobs().get(0).reason());

            finish.countDown();
            Assertions.assertTrue(future.get(1, TimeUnit.SECONDS));
        } finally {
            executorService.shutdownNow();
        }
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
