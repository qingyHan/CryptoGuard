package com.crypto.collector.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BybitReconnectDispatcherTest {

    @Test
    void submitShouldReturnImmediatelyAndSuppressConcurrentReconnects() throws Exception {
        BybitReconnectDispatcher dispatcher = new BybitReconnectDispatcher();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();

        assertTimeoutPreemptively(Duration.ofMillis(500), () -> assertTrue(dispatcher.submit(() -> {
            attempts.incrementAndGet();
            started.countDown();
            await(release);
        })));

        assertTrue(started.await(1, TimeUnit.SECONDS));
        assertFalse(dispatcher.submit(attempts::incrementAndGet));
        release.countDown();
        assertTrue(waitUntil(() -> !dispatcher.isInFlight(), Duration.ofSeconds(1)));
        assertTrue(dispatcher.submit(attempts::incrementAndGet));
        assertTrue(waitUntil(() -> attempts.get() == 2, Duration.ofSeconds(1)));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean waitUntil(java.util.function.BooleanSupplier condition, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10L);
        }
        return condition.getAsBoolean();
    }
}
