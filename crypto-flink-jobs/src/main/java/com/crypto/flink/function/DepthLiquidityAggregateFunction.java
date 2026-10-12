package com.crypto.flink.function;

import com.crypto.common.analytics.OrderBookAnalytics;
import com.crypto.common.entity.DepthEvent;
import com.crypto.flink.model.DepthLiquidityMetrics;
import org.apache.flink.api.common.functions.AggregateFunction;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** 对有效的双边 top-N 盘口快照计算窗口流动性指标。 */
public class DepthLiquidityAggregateFunction implements AggregateFunction<
        DepthEvent, DepthLiquidityAggregateFunction.Accumulator, DepthLiquidityMetrics> {

    private static final long serialVersionUID = 1L;
    private static final int SCALE = 12;

    private final BigDecimal depthBandRatio;

    private DepthLiquidityAggregateFunction(BigDecimal depthBandRatio) {
        this.depthBandRatio = depthBandRatio;
    }

    /** 在创建 Flink 函数前完成配置校验，避免无效函数进入作业图。 */
    public static DepthLiquidityAggregateFunction create(BigDecimal depthBandRatio) {
        if (depthBandRatio == null || depthBandRatio.signum() <= 0) {
            throw new IllegalArgumentException("盘口统计带宽必须大于 0");
        }
        return new DepthLiquidityAggregateFunction(depthBandRatio);
    }

    @Override
    public Accumulator createAccumulator() {
        return new Accumulator();
    }

    @Override
    public Accumulator add(DepthEvent event, Accumulator accumulator) {
        if (!isAnalyzable(event)) {
            return accumulator;
        }
        BigDecimal spread = OrderBookAnalytics.relativeSpread(event);
        BigDecimal imbalance = OrderBookAnalytics.imbalance(event, depthBandRatio);
        if (spread == null || spread.signum() < 0 || imbalance == null) {
            return accumulator;
        }

        BigDecimal bidDepth = OrderBookAnalytics.depthWithin(
                event, OrderBookAnalytics.Side.SELL, depthBandRatio);
        BigDecimal askDepth = OrderBookAnalytics.depthWithin(
                event, OrderBookAnalytics.Side.BUY, depthBandRatio);
        BigDecimal totalDepth = bidDepth.add(askDepth);
        if (totalDepth.signum() <= 0) {
            return accumulator;
        }

        accumulator.exchange = event.getExchange();
        accumulator.stdSymbol = event.getSymbol();
        accumulator.sumRelativeSpread = accumulator.sumRelativeSpread.add(spread);
        accumulator.maxRelativeSpread = accumulator.maxRelativeSpread.max(spread);
        accumulator.sumImbalance = accumulator.sumImbalance.add(imbalance);
        accumulator.maxAbsImbalance = accumulator.maxAbsImbalance.max(imbalance.abs());
        accumulator.sumBidDepth = accumulator.sumBidDepth.add(bidDepth);
        accumulator.sumAskDepth = accumulator.sumAskDepth.add(askDepth);
        accumulator.sumTotalDepth = accumulator.sumTotalDepth.add(totalDepth);
        accumulator.minTotalDepth = accumulator.count == 0
                ? totalDepth
                : accumulator.minTotalDepth.min(totalDepth);
        accumulator.count++;

        long eventTime = safeLong(event.getEventTime());
        if (eventTime >= accumulator.latestEventTime) {
            accumulator.latestEventTime = eventTime;
            accumulator.latestUpdateId = safeLong(event.getLastUpdateId());
            accumulator.latestMidPrice = event.midPrice();
            accumulator.lastTotalDepth = totalDepth;
        }
        long ingestTime = safeLong(event.getIngestTime());
        if (eventTime > 0L && ingestTime >= eventTime) {
            accumulator.maxEventLagMs = Math.max(accumulator.maxEventLagMs, ingestTime - eventTime);
        }
        return accumulator;
    }

    @Override
    public DepthLiquidityMetrics getResult(Accumulator accumulator) {
        long count = accumulator.count;
        return DepthLiquidityMetrics.builder()
                .exchange(accumulator.exchange)
                .stdSymbol(accumulator.stdSymbol)
                .avgRelativeSpread(average(accumulator.sumRelativeSpread, count))
                .maxRelativeSpread(accumulator.maxRelativeSpread)
                .avgImbalance(average(accumulator.sumImbalance, count))
                .maxAbsImbalance(accumulator.maxAbsImbalance)
                .avgBidDepthBaseQty(average(accumulator.sumBidDepth, count))
                .avgAskDepthBaseQty(average(accumulator.sumAskDepth, count))
                .minTotalDepthBaseQty(accumulator.minTotalDepth)
                .avgTotalDepthBaseQty(average(accumulator.sumTotalDepth, count))
                .lastTotalDepthBaseQty(accumulator.lastTotalDepth)
                .depthDropRatio(BigDecimal.ZERO)
                .sampleCount(count)
                .latestEventTime(accumulator.latestEventTime)
                .latestUpdateId(accumulator.latestUpdateId)
                .maxEventLagMs(accumulator.maxEventLagMs)
                .latestMidPrice(accumulator.latestMidPrice)
                .processedAt(System.currentTimeMillis())
                .build();
    }

    @Override
    public Accumulator merge(Accumulator left, Accumulator right) {
        if (right.count == 0) {
            return left;
        }
        if (left.count == 0) {
            return right;
        }
        left.sumRelativeSpread = left.sumRelativeSpread.add(right.sumRelativeSpread);
        left.maxRelativeSpread = left.maxRelativeSpread.max(right.maxRelativeSpread);
        left.sumImbalance = left.sumImbalance.add(right.sumImbalance);
        left.maxAbsImbalance = left.maxAbsImbalance.max(right.maxAbsImbalance);
        left.sumBidDepth = left.sumBidDepth.add(right.sumBidDepth);
        left.sumAskDepth = left.sumAskDepth.add(right.sumAskDepth);
        left.sumTotalDepth = left.sumTotalDepth.add(right.sumTotalDepth);
        left.minTotalDepth = left.minTotalDepth.min(right.minTotalDepth);
        left.count += right.count;
        left.maxEventLagMs = Math.max(left.maxEventLagMs, right.maxEventLagMs);
        if (right.latestEventTime >= left.latestEventTime) {
            left.exchange = right.exchange;
            left.stdSymbol = right.stdSymbol;
            left.latestEventTime = right.latestEventTime;
            left.latestUpdateId = right.latestUpdateId;
            left.latestMidPrice = right.latestMidPrice;
            left.lastTotalDepth = right.lastTotalDepth;
        }
        return left;
    }

    private boolean isAnalyzable(DepthEvent event) {
        return event != null && event.isUsableSnapshot()
                && safeLong(event.getEventTime()) > 0L
                && event.getBids() != null && !event.getBids().isEmpty()
                && event.getAsks() != null && !event.getAsks().isEmpty()
                && event.midPrice() != null && event.midPrice().signum() > 0;
    }

    private static BigDecimal average(BigDecimal sum, long count) {
        return count <= 0 ? BigDecimal.ZERO : sum.divide(BigDecimal.valueOf(count), SCALE, RoundingMode.HALF_UP);
    }

    private static long safeLong(Long value) {
        return value == null ? 0L : value;
    }

    /** Flink 可序列化窗口累加器。 */
    public static class Accumulator implements Serializable {
        private static final long serialVersionUID = 1L;
        private String exchange;
        private String stdSymbol;
        private BigDecimal sumRelativeSpread = BigDecimal.ZERO;
        private BigDecimal maxRelativeSpread = BigDecimal.ZERO;
        private BigDecimal sumImbalance = BigDecimal.ZERO;
        private BigDecimal maxAbsImbalance = BigDecimal.ZERO;
        private BigDecimal sumBidDepth = BigDecimal.ZERO;
        private BigDecimal sumAskDepth = BigDecimal.ZERO;
        private BigDecimal sumTotalDepth = BigDecimal.ZERO;
        private BigDecimal minTotalDepth = BigDecimal.ZERO;
        private BigDecimal lastTotalDepth = BigDecimal.ZERO;
        private BigDecimal latestMidPrice = BigDecimal.ZERO;
        private long count;
        private long latestEventTime;
        private long latestUpdateId;
        private long maxEventLagMs;
    }
}
