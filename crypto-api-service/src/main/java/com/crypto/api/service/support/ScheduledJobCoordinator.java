package com.crypto.api.service.support;

/**
 * Coordinates scheduled jobs so the trigger layer can stay thin while the
 * execution policy remains replaceable. The current implementation is local
 * process only; a distributed lock can be introduced later behind this
 * interface without rewriting every scheduler.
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
