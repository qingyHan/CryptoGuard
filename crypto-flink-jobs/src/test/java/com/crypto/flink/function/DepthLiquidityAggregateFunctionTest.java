package com.crypto.flink.function;

import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.crypto.flink.model.DepthLiquidityMetrics;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DepthLiquidityAggregateFunctionTest {

    @Test
    void 单个有效快照应计算价差深度与采集延迟() {
        DepthLiquidityAggregateFunction function =
                DepthLiquidityAggregateFunction.create(new BigDecimal("0.02"));
        DepthLiquidityAggregateFunction.Accumulator accumulator = function.add(
                depth("99", "2", "98", "3", "101", "1", "102", "4"),
                function.createAccumulator());

        DepthLiquidityMetrics result = function.getResult(accumulator);

        assertEquals("binance", result.getExchange());
        assertEquals("BTC-USDT", result.getStdSymbol());
        assertDecimal("0.02", result.getAvgRelativeSpread());
        assertDecimal("0", result.getAvgImbalance());
        assertDecimal("5", result.getAvgBidDepthBaseQty());
        assertDecimal("5", result.getAvgAskDepthBaseQty());
        assertDecimal("10", result.getAvgTotalDepthBaseQty());
        assertDecimal("10", result.getLastTotalDepthBaseQty());
        assertDecimal("100", result.getLatestMidPrice());
        assertEquals(1L, result.getSampleCount());
        assertEquals(25L, result.getMaxEventLagMs());
        assertEquals(42L, result.getLatestUpdateId());
    }

    @Test
    void 交叉盘口不应进入统计() {
        DepthLiquidityAggregateFunction function =
                DepthLiquidityAggregateFunction.create(new BigDecimal("0.02"));
        DepthEvent crossed = depth("101", "2", "100", "3", "99", "1", "102", "4");

        DepthLiquidityMetrics result = function.getResult(
                function.add(crossed, function.createAccumulator()));

        assertEquals(0L, result.getSampleCount());
    }

    @Test
    void 内部坏档位或未排序不能进入流动性统计() {
        var function = DepthLiquidityAggregateFunction.create(new BigDecimal("0.02"));
        for (DepthEvent invalid : List.of(
                depth("99", "2", "98", "-1", "101", "1", "102", "4"),
                depth("98", "2", "99", "3", "101", "1", "102", "4"),
                depth("99", "2", "98", "3", "102", "1", "101", "4"))) {
            assertEquals(0, function.getResult(function.add(invalid, function.createAccumulator())).getSampleCount());
        }
    }

    @Test
    void 合并累加器应保留最新快照和全局最小深度() {
        DepthLiquidityAggregateFunction function =
                DepthLiquidityAggregateFunction.create(new BigDecimal("0.02"));
        DepthLiquidityAggregateFunction.Accumulator first = function.add(
                depth("99", "2", "98", "3", "101", "1", "102", "4"),
                function.createAccumulator());
        DepthEvent latest = depth("99", "1", "98", "1", "101", "2", "102", "2");
        latest.setEventTime(1_700_000_000_100L);
        latest.setLastUpdateId(43L);
        DepthLiquidityAggregateFunction.Accumulator second = function.add(latest, function.createAccumulator());

        DepthLiquidityMetrics result = function.getResult(function.merge(first, second));

        assertEquals(2L, result.getSampleCount());
        assertDecimal("6", result.getMinTotalDepthBaseQty());
        assertDecimal("8", result.getAvgTotalDepthBaseQty());
        assertDecimal("6", result.getLastTotalDepthBaseQty());
        assertEquals(43L, result.getLatestUpdateId());
    }

    private static DepthEvent depth(
            String bid1Price, String bid1Qty, String bid2Price, String bid2Qty,
            String ask1Price, String ask1Qty, String ask2Price, String ask2Qty) {
        long eventTime = 1_700_000_000_000L;
        return DepthEvent.builder()
                .exchange("binance")
                .symbol("BTC-USDT")
                .eventTime(eventTime)
                .ingestTime(eventTime + 25L)
                .lastUpdateId(42L)
                .bids(List.of(level(bid1Price, bid1Qty), level(bid2Price, bid2Qty)))
                .asks(List.of(level(ask1Price, ask1Qty), level(ask2Price, ask2Qty)))
                .build();
    }

    private static OrderBookLevel level(String price, String qty) {
        return new OrderBookLevel(new BigDecimal(price), new BigDecimal(qty));
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
