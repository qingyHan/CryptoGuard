package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;

/**
 * 将 K 线时间固定为事件时间窗口的规范边界。
 *
 * <p>聚合器只负责 OHLCV；窗口起止时间必须来自 Flink Window，而不能由窗口中第一条、
 * 最后一条实际到达的数据决定。这样即使窗口首尾数据缺失，K 线主键仍保持稳定。</p>
 */
public class KlineWindowBoundaryFunction
        extends ProcessWindowFunction<KlineData, KlineData, String, TimeWindow> {

    private static final long serialVersionUID = 1L;

    @Override
    public void process(
            String key,
            Context context,
            Iterable<KlineData> elements,
            Collector<KlineData> out) {
        KlineData kline = elements.iterator().next();
        out.collect(applyBoundary(kline, context.window().getStart(), context.window().getEnd()));
    }

    static KlineData applyBoundary(KlineData kline, long windowStartInclusive, long windowEndExclusive) {
        if (kline == null) {
            return null;
        }
        kline.setOpenTime(DateTimeUtil.timestampToUtcDateTime(windowStartInclusive));
        kline.setCloseTime(DateTimeUtil.timestampToUtcDateTime(windowEndExclusive - 1L));
        return kline;
    }
}
