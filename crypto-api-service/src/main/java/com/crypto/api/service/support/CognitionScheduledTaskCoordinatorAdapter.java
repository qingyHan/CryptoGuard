package com.crypto.api.service.support;

import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;
import org.springframework.stereotype.Component;

/** Connects cognition background tasks to the API runtime's distributed scheduler policy. */
@Component
public class CognitionScheduledTaskCoordinatorAdapter implements ScheduledTaskCoordinator {

    private final ScheduledJobCoordinator delegate;

    public CognitionScheduledTaskCoordinatorAdapter(ScheduledJobCoordinator delegate) {
        this.delegate = delegate;
    }

    @Override
    public boolean run(String taskName, Runnable action) {
        return delegate.run(taskName, action);
    }
}
