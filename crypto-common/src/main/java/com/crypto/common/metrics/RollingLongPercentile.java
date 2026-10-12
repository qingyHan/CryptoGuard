package com.crypto.common.metrics;

import java.util.Arrays;

/**
 * 固定容量的长整型滚动分位数窗口。
 *
 * <p>只保留最近 {@code capacity} 个样本，查询时复制并排序当前窗口。该实现适合延迟等
 * 小窗口运行指标，不依赖外部统计库，也不会把指数平滑值误标为 P95。</p>
 */
public final class RollingLongPercentile {

    private final long[] samples;
    private int nextIndex;
    private int sampleCount;

    public RollingLongPercentile(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.samples = new long[capacity];
    }

    /** 记录一个非负样本。 */
    public synchronized void record(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("value must be non-negative");
        }
        samples[nextIndex] = value;
        nextIndex = (nextIndex + 1) % samples.length;
        sampleCount = Math.min(sampleCount + 1, samples.length);
    }

    /**
     * 返回当前窗口的分位数；没有样本时返回 {@code null}。
     *
     * @param percentile 取值范围 {@code (0, 1]}
     */
    public synchronized Long valueAt(double percentile) {
        if (!Double.isFinite(percentile) || percentile <= 0.0d || percentile > 1.0d) {
            throw new IllegalArgumentException("percentile must be in (0, 1]");
        }
        if (sampleCount == 0) {
            return null;
        }
        long[] snapshot = Arrays.copyOf(samples, sampleCount);
        Arrays.sort(snapshot);
        int index = Math.max(0, Math.min(snapshot.length - 1,
                (int) Math.ceil(percentile * snapshot.length) - 1));
        return snapshot[index];
    }

    public synchronized int sampleCount() {
        return sampleCount;
    }
}
