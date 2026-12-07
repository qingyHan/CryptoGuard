package com.crypto.cognition.port.outbound;

import java.time.Duration;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** 统一已认证认知调用的本地计时和跨服务截止时间。 */
public final class CognitionRequestBudget {
    public static final String HEADER = "X-Cognition-Deadline-Ms";
    public static final String DEADLINE_EXCEEDED_CODE = "cognition_deadline_exceeded";
    public static final String INVALID_DEADLINE_CODE = "invalid_cognition_deadline";
    private static final Pattern WIRE_TIME = Pattern.compile("[1-9][0-9]{0,18}");
    private static final ThreadLocal<CognitionRequestBudget> CURRENT = new ThreadLocal<>();

    private final long epochMs;
    private final long monotonicEndNanos;

    private CognitionRequestBudget(long epochMs, long monotonicEndNanos) {
        this.epochMs = epochMs;
        this.monotonicEndNanos = monotonicEndNanos;
    }

    public static Duration configuredTimeout(long millis) {
        if (millis <= 0 || millis > Long.MAX_VALUE / 1_000_000L) {
            throw new IllegalArgumentException("invalid cognition timeout");
        }
        return Duration.ofMillis(millis);
    }

    public static CognitionRequestBudget start(Duration limit) {
        long nowNanos = System.nanoTime();
        long nowMs = System.currentTimeMillis();
        return new CognitionRequestBudget(nowMs + limit.toMillis(), nowNanos + limit.toNanos());
    }

    public static CognitionRequestBudget forInvocation(Duration localLimit) {
        CognitionRequestBudget local = start(localLimit);
        CognitionRequestBudget parent = CURRENT.get();
        if (parent == null) return local;
        long left = parent.remainingNanos();
        return new CognitionRequestBudget(Math.min(parent.epochMs, local.epochMs),
                left <= localLimit.toNanos() ? parent.monotonicEndNanos : local.monotonicEndNanos);
    }

    public static CognitionRequestBudget received(String deadline, Duration localLimit) {
        if (deadline == null || !WIRE_TIME.matcher(deadline).matches()) {
            throw new IllegalArgumentException(INVALID_DEADLINE_CODE);
        }
        long incoming = Long.parseLong(deadline);
        long nowNanos = System.nanoTime();
        long nowMs = System.currentTimeMillis();
        long effective = Math.min(incoming, nowMs + localLimit.toMillis());
        if (effective <= nowMs) throw new Expired();
        return new CognitionRequestBudget(effective, nowNanos + Duration.ofMillis(effective - nowMs).toNanos());
    }

    public String wireValue() {
        return Long.toString(epochMs);
    }

    public long remainingNanos() {
        long remaining = monotonicEndNanos - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) throw new Expired();
        return remaining;
    }

    public void requireTime() {
        remainingNanos();
    }

    public static CognitionRequestBudget current() {
        return CURRENT.get();
    }

    public static void requireCurrentTime() {
        CognitionRequestBudget budget = CURRENT.get();
        if (budget != null) budget.requireTime();
    }

    /** 在当前线程绑定预算，清理时恢复原有绑定。 */
    public Runnable bind() {
        requireTime();
        CognitionRequestBudget previous = CURRENT.get();
        CURRENT.set(this);
        return () -> {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        };
    }

    public <T> T run(Supplier<T> work) {
        var restore = bind();
        try {
            return work.get();
        } finally {
            restore.run();
        }
    }

    public static final class Expired extends RuntimeException {
        public Expired() {
            super(DEADLINE_EXCEEDED_CODE);
        }

        public Expired(Throwable cause) {
            super(DEADLINE_EXCEEDED_CODE, cause);
        }
    }
}
