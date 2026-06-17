package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import org.apache.flink.api.common.functions.AggregateFunction;

/**
 * 价格窗口聚合器：保留原首尾 K 线口径，同时计算窗口内 realized volatility。
 */
public class PriceChangeWithVolatilityCalculator implements
        AggregateFunction<KlineData, PriceChangeAccumulator, PriceChangeWindow> {

    private static final long serialVersionUID = 1L;

    private final PriceChangeCalculator delegate = new PriceChangeCalculator();

    @Override
    public PriceChangeAccumulator createAccumulator() {
        return delegate.createAccumulator();
    }

    @Override
    public PriceChangeAccumulator add(KlineData value, PriceChangeAccumulator accumulator) {
        return delegate.add(value, accumulator);
    }

    @Override
    public PriceChangeWindow getResult(PriceChangeAccumulator accumulator) {
        return new PriceChangeWindow(
                accumulator.getSymbol(),
                accumulator.getFirstKline(),
                accumulator.getLastKline(),
                RealizedVolatilityThresholds.realizedVolatilityPct(accumulator.getKlines()));
    }

    @Override
    public PriceChangeAccumulator merge(PriceChangeAccumulator a, PriceChangeAccumulator b) {
        return delegate.merge(a, b);
    }
}
