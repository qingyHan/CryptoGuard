package com.crypto.api.service.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Local-process scheduled job coordinator.
 */
@Slf4j
@Component
public class LocalScheduledJobCoordinator implements ScheduledJobCoordinator {

    private final ConcurrentMap<String, ReentrantLock> jobLocks = new ConcurrentHashMap<>();

    @Override
    public boolean run(String jobName, Runnable action) {
        if (jobName == null || jobName.isBlank()) {
            throw new IllegalArgumentException("jobName must not be blank");
        }
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }

        ReentrantLock lock = jobLocks.computeIfAbsent(jobName, ignored -> new ReentrantLock());
        if (!lock.tryLock()) {
            log.info("Skip scheduled job because previous run is still active: {}", jobName);
            return false;
        }

        long startedAt = System.nanoTime();
        try {
            log.debug("Start scheduled job: {}", jobName);
            action.run();
            return true;
        } catch (RuntimeException | Error ex) {
            log.error("Scheduled job failed: {}", jobName, ex);
            throw ex;
        } finally {
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            lock.unlock();
            log.debug("Finish scheduled job: {} durationMs={}", jobName, durationMs);
        }
    }
}
