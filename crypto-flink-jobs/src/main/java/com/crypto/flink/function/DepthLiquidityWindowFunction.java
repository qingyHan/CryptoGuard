package com.crypto.flink.function;

import com.crypto.flink.model.DepthLiquidityMetrics;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;

/** 把事件时间窗口边界写入聚合结果，并丢弃没有有效样本的窗口。 */
public class DepthLiquidityWindowFunction
        extends ProcessWindowFunction<DepthLiquidityMetrics, DepthLiquidityMetrics, String, TimeWindow> {

    private static final long serialVersionUID = 1L;

    @Override
    public void process(String key, Context context, Iterable<DepthLiquidityMetrics> elements,
                        Collector<DepthLiquidityMetrics> out) {
        DepthLiquidityMetrics metrics = elements.iterator().next();
        if (metrics.getSampleCount() <= 0L) {
            return;
        }
        metrics.setWindowStart(context.window().getStart());
        metrics.setWindowEnd(context.window().getEnd());
        out.collect(metrics);
    }
}
