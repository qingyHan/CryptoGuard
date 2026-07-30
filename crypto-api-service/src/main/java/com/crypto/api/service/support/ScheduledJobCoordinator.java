package com.crypto.api.service.support;

/**
 * Coordinates scheduled jobs so the trigger layer can stay thin while the
 * execution policy remains replaceable. The primary implementation uses a
 * renewable Redis lock and an execution guard; a local-process implementation
 * is retained as the explicitly configured/failure fallback.
 */
public interface ScheduledJobCoordinator {

    /**
     * Runs the given action only when the same job is not already active.
     *
     * @param jobName unique logical job name
     * @param action job body
     * @return true when the action executed, false when it was skipped
     */
    boolean run(String jobName, Runnable action);
}
