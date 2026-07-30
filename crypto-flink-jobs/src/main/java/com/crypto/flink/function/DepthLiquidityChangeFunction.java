package com.crypto.flink.function;

import com.crypto.flink.model.DepthLiquidityMetrics;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.StateTtlConfig;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;

/** 计算相邻一分钟窗口的总盘口深度下降比例。 */
public class DepthLiquidityChangeFunction
        extends KeyedProcessFunction<String, DepthLiquidityMetrics, DepthLiquidityMetrics> {

    private static final long serialVersionUID = 1L;
    private transient ValueState<BigDecimal> previousAverageDepth;

    @Override
    public void open(OpenContext openContext) {
        ValueStateDescriptor<BigDecimal> descriptor = new ValueStateDescriptor<>(
                "depth-liquidity-previous-average", BigDecimal.class);
        descriptor.enableTimeToLive(StateTtlConfig.newBuilder(Duration.ofDays(7))
                .setUpdateType(StateTtlConfig.UpdateType.OnCreateAndWrite)
                .setStateVisibility(StateTtlConfig.StateVisibility.NeverReturnExpired)
                .cleanupInRocksdbCompactFilter(1000)
                .build());
        previousAverageDepth = getRuntimeContext().getState(descriptor);
    }

    @Override
    public void processElement(DepthLiquidityMetrics metrics, Context context,
                               Collector<DepthLiquidityMetrics> out) throws Exception {
        BigDecimal current = metrics.getAvgTotalDepthBaseQty();
        metrics.setDepthDropRatio(calculateDropRatio(previousAverageDepth.value(), current));
        if (current != null && current.signum() > 0) {
            previousAverageDepth.update(current);
        }
        out.collect(metrics);
    }

    public static BigDecimal calculateDropRatio(BigDecimal previous, BigDecimal current) {
        if (previous == null || previous.signum() <= 0 || current == null || current.signum() < 0
                || current.compareTo(previous) >= 0) {
            return BigDecimal.ZERO;
        }
        return previous.subtract(current).divide(previous, 12, RoundingMode.HALF_UP);
    }
}
