package com.crypto.api.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 限制单个用户同时占用的 Agent SSE 流，避免长连接耗尽 servlet 与 Sidecar 执行资源。
 */
@Component
public class CognitionStreamAdmissionGuard {

    private final int perUserLimit;
    private final ConcurrentHashMap<Long, UserAdmission> activeByUser = new ConcurrentHashMap<>();

    public CognitionStreamAdmissionGuard(
            @Value("${cognition.agent.stream.max-active-per-user:2}") int perUserLimit) {
        this.perUserLimit = Math.max(1, perUserLimit);
    }

    public Permit tryAcquire(long userId) {
        AtomicBoolean acquired = new AtomicBoolean();
        activeByUser.compute(userId, (ignored, admission) -> {
            UserAdmission current = admission == null ? new UserAdmission() : admission;
            if (current.active < perUserLimit) {
                current.active++;
                acquired.set(true);
            }
            return current;
        });
        return acquired.get() ? new Permit(this, userId) : null;
    }

    int activeFor(long userId) {
        UserAdmission admission = activeByUser.get(userId);
        return admission == null ? 0 : admission.active;
    }

    private void release(long userId) {
        activeByUser.compute(userId, (ignored, admission) -> {
            if (admission == null || admission.active <= 0) {
                throw new IllegalStateException("cognition stream admission permit released more than once");
            }
            admission.active--;
            return admission.active == 0 ? null : admission;
        });
    }

    private static final class UserAdmission {
        private int active;
    }

    public static final class Permit implements AutoCloseable {
        private final CognitionStreamAdmissionGuard guard;
        private final long userId;
        private boolean closed;

        private Permit(CognitionStreamAdmissionGuard guard, long userId) {
            this.guard = guard;
            this.userId = userId;
        }

        @Override
        public synchronized void close() {
            if (!closed) {
                closed = true;
                guard.release(userId);
            }
        }
    }
}
