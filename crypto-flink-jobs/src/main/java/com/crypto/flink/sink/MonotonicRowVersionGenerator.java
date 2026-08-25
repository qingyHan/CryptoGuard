package com.crypto.flink.sink;

/**
 * 生成可写入 ClickHouse {@code UInt64} 的单调行版本。
 *
 * <p>高位为逻辑毫秒，随后是 10 位 Flink subtask 和 10 位毫秒内序号。
 * 同一 writer 内即使系统时钟回拨也保持严格递增；不同 subtask 在同一毫秒也有稳定顺序。</p>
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
