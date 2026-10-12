package com.crypto.flink.sink;

import com.crypto.common.utils.DateTimeUtil;

import java.time.LocalDateTime;

/**
 * 生成可写入 ClickHouse {@code UInt64} 的单调行版本。
 *
 * <p>高位为业务写入逻辑毫秒，随后是 10 位 Flink subtask 和 10 位毫秒内序号。
 * 同一 writer 内即使时间倒退也保持严格递增；不同 subtask 在同一毫秒也有稳定顺序。
 * 调用方应传入 {@code insertTime}，历史回填传入业务 {@code openTime}，避免回填覆盖实时结果。</p>
 */
public final class MonotonicRowVersionGenerator {

    private static final int SUBTASK_BITS = 10;
    private static final int SEQUENCE_BITS = 10;
    private static final int MAX_COMPONENT = (1 << SUBTASK_BITS) - 1;
    private static final int TIMESTAMP_SHIFT = SUBTASK_BITS + SEQUENCE_BITS;

    private final int subtaskIndex;
    private long logicalMillis = -1L;
    private int sequence;

    public MonotonicRowVersionGenerator(int subtaskIndex) {
        if (subtaskIndex < 0 || subtaskIndex > MAX_COMPONENT) {
            throw new IllegalArgumentException("subtaskIndex must be between 0 and 1023");
        }
        this.subtaskIndex = subtaskIndex;
    }

    public synchronized long nextVersion() {
        return nextVersion(System.currentTimeMillis());
    }

    /**
     * 以业务写入时间生成版本。实时 K 线使用 insertTime，历史回填使用 openTime，
     * 这样回填不会因为“晚执行”而覆盖已经存在的实时修正。
     */
    public synchronized long nextVersion(LocalDateTime sourceTime) {
        long millis = sourceTime == null
                ? System.currentTimeMillis()
                : DateTimeUtil.utcDateTimeToInstant(sourceTime).toEpochMilli();
        return nextVersion(millis);
    }

    synchronized long nextVersion(long wallClockMillis) {
        if (wallClockMillis > logicalMillis) {
            logicalMillis = wallClockMillis;
            sequence = 0;
        } else if (sequence < MAX_COMPONENT) {
            sequence++;
        } else {
            logicalMillis++;
            sequence = 0;
        }
        return (logicalMillis << TIMESTAMP_SHIFT)
                | ((long) subtaskIndex << SEQUENCE_BITS)
                | sequence;
    }
}
