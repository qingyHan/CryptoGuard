package com.crypto.flink.function;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.enums.AlertSeverity;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * ArbitrageAnalysisFunction 单测
 * <p>
 * 核心断言：套利触发判据是 <b>净价差</b>（毛价差 − 往返成本 0.25%），
 * 而非裸价差。即一笔扣完手续费/滑点后仍亏损的"价差"不应被标成机会。
 * 往返成本 = 2 × 0.1% taker + 0.05% 滑点 = 0.25%。
 */
class ArbitrageAnalysisFunctionTest {

    private static final String SYMBOL = "BTC-USDT";

    private KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> newHarness()
            throws Exception {
        ArbitrageAnalysisFunction function = new ArbitrageAnalysisFunction();
        KeyedProcessOperator<String, TradeEvent, TradeEvent> operator = new KeyedProcessOperator<>(function);
        KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness =
                new KeyedOneInputStreamOperatorTestHarness<>(operator, TradeEvent::getSymbol, Types.STRING);
        harness.open();
        return harness;
    }

    private TradeEvent trade(String exchange, String price, long ts) {
        return TradeEvent.builder()
                .symbol(SYMBOL)
                .sourceExchange(exchange)
                .price(new BigDecimal(price))
                .quantity(new BigDecimal("0.1"))
                .eventTime(ts)
                .build();
    }

    private ConcurrentLinkedQueue<StreamRecord<AlertRecord>> sideOutput(
            KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness) {
        return harness.getSideOutput(ArbitrageAnalysisFunction.ARBITRAGE_ALERTS);
    }

    /** 毛价差 0.05% —— 远低于成本，不触发。 */
    @Test
    void tinySpread_belowCost_noAlert() throws Exception {
        var harness = newHarness();
        long t = 1000L;
        harness.processElement(trade("OKX", "100", t), t);
        harness.processElement(trade("BINANCE", "100.05", t + 1000), t + 1000);

        var out = sideOutput(harness);
        Assertions.assertTrue(out == null || out.isEmpty(),
                "0.05% 毛价差扣成本后净亏损，不应触发");
        harness.close();
    }

    /**
     * 毛价差 0.15% —— 旧实现（裸 0.1% 阈值）会触发，但扣掉 0.25% 往返成本后净价差 = -0.10%，
     * 这是注定亏损单，新实现必须 <b>不</b> 触发。这是本次修复的关键回归点。
     */
    @Test
    void spreadBelowRoundTripCost_noAlert() throws Exception {
        var harness = newHarness();
        long t = 1000L;
        harness.processElement(trade("OKX", "100", t), t);
        harness.processElement(trade("BINANCE", "100.15", t + 1000), t + 1000);

        var out = sideOutput(harness);
        Assertions.assertTrue(out == null || out.isEmpty(),
                "0.15% 毛价差 < 0.25% 往返成本，净亏损，不应触发（旧实现的 bug 点）");
        harness.close();
    }

    /**
     * 毛价差 0.5% → 净价差 0.25%，应触发 MEDIUM；
     * changePercent 应等于净价差 0.25%，message 含"净价差"。
     */
    @Test
    void netProfit_triggersMediumAlert() throws Exception {
        var harness = newHarness();
        long t = 1000L;
        harness.processElement(trade("OKX", "100", t), t);
        harness.processElement(trade("BINANCE", "100.50", t + 1000), t + 1000);

        var out = sideOutput(harness);
        Assertions.assertNotNull(out);
        Assertions.assertEquals(1, out.size());

        AlertRecord alert = out.iterator().next().getValue();
        Assertions.assertEquals(SYMBOL, alert.getSymbol());
        Assertions.assertTrue(alert.getMessage().contains("净价差"));
        Assertions.assertEquals(AlertSeverity.MEDIUM, alert.getSeverity());
        // 净价差 = 0.5% − 0.25% = 0.25%
        Assertions.assertEquals(0.25, alert.getChangePercent().doubleValue(), 1e-6);
        Assertions.assertEquals(0.0025, ((Number) alert.getMetadata().get("netSpread")).doubleValue(), 1e-9);
        Assertions.assertEquals(0.005, ((Number) alert.getMetadata().get("grossSpread")).doubleValue(), 1e-9);
        harness.close();
    }

    /** 毛价差 1.0% → 净价差 0.75% (>0.5%) → HIGH 严重度。 */
    @Test
    void largeNetProfit_triggersHighSeverity() throws Exception {
        var harness = newHarness();
        long t = 1000L;
        harness.processElement(trade("OKX", "100", t), t);
        harness.processElement(trade("BINANCE", "101.00", t + 1000), t + 1000);

        var out = sideOutput(harness);
        Assertions.assertNotNull(out);
        Assertions.assertEquals(1, out.size());

        AlertRecord alert = out.iterator().next().getValue();
        Assertions.assertEquals(AlertSeverity.HIGH, alert.getSeverity());
        Assertions.assertEquals(0.75, alert.getChangePercent().doubleValue(), 1e-6);
        harness.close();
    }

    /**
     * 陈旧报价剔除：OKX 报价后超过 10s 才来 BINANCE 报价，OKX 已 stale，
     * 仅剩 1 个活跃交易所 → activeCount < 2 → 即使价差很大也不触发。
     */
    @Test
    void staleQuote_excludedFromComparison() throws Exception {
        var harness = newHarness();
        long t = 1000L;
        harness.processElement(trade("OKX", "100", t), t);
        // 20s 之后才来另一所报价；OKX 报价已超过 10s 过期窗口
        harness.processElement(trade("BINANCE", "101.00", t + 20_000), t + 20_000);

        var out = sideOutput(harness);
        Assertions.assertTrue(out == null || out.isEmpty(),
                "对手所报价已陈旧，活跃交易所不足 2 个，不应触发");
        harness.close();
    }
}
