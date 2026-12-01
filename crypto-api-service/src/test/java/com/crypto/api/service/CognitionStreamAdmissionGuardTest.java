package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CognitionStreamAdmissionGuardTest {

    @Test
    void concurrentAcquireNeverExceedsPerUserLimit() throws Exception {
        CognitionStreamAdmissionGuard guard = new CognitionStreamAdmissionGuard(1);
        int workers = 24;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch attempted = new CountDownLatch(workers);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger observedMax = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < workers; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    CognitionStreamAdmissionGuard.Permit permit = guard.tryAcquire(42L);
                    if (permit == null) {
                        attempted.countDown();
                        return null;
                    }
                    try (permit) {
                        int current = active.incrementAndGet();
                        observedMax.accumulateAndGet(current, Math::max);
                        attempted.countDown();
                        release.await();
                    } finally {
                        active.decrementAndGet();
                    }
                    return null;
                }));
            }
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            assertTrue(attempted.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, observedMax.get());
            assertNull(guard.tryAcquire(42L));
            release.countDown();
            for (Future<?> future : futures) {
                future.get(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            assertEquals(0, active.get());
            CognitionStreamAdmissionGuard.Permit next = guard.tryAcquire(42L);
            assertNotNull(next);
            assertNull(guard.tryAcquire(42L));
            next.close();
            next.close();
            try (var afterRepeatedClose = guard.tryAcquire(42L)) {
                assertNotNull(afterRepeatedClose);
                assertNull(guard.tryAcquire(42L));
            }
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
