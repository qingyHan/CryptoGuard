package com.crypto.api.service.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

class LocalScheduledJobCoordinatorTest {

    @Test
    void runShouldSkipWhenSameJobIsAlreadyActive() throws Exception {
        LocalScheduledJobCoordinator coordinator = new LocalScheduledJobCoordinator();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Future<Boolean> firstRun = executor.submit(() -> coordinator.run("job-a", () -> {
            started.countDown();
            awaitLatch(release);
        }));

        Assertions.assertTrue(started.await(1, TimeUnit.SECONDS));
        Assertions.assertFalse(coordinator.run("job-a", () -> Assertions.fail("second run should be skipped")));

        release.countDown();
        Assertions.assertTrue(firstRun.get(1, TimeUnit.SECONDS));
        Assertions.assertTrue(coordinator.run("job-a", () -> { }));

        executor.shutdownNow();
    }

    @Test
    void runShouldReleaseLockAfterFailure() {
        LocalScheduledJobCoordinator coordinator = new LocalScheduledJobCoordinator();

        IllegalStateException ex = Assertions.assertThrows(IllegalStateException.class,
                () -> coordinator.run("job-b", () -> {
                    throw new IllegalStateException("boom");
                }));

        Assertions.assertEquals("boom", ex.getMessage());
        Assertions.assertTrue(coordinator.run("job-b", () -> { }));
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting", ex);
        }
    }
}
