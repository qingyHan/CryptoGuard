package com.crypto.flink.function;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.TradeEvent;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Collection;

class ArbitrageAnalysisFunctionTest {

    @Test
    void testArbitrageDetectionWithTestHarness() throws Exception {
        ArbitrageAnalysisFunction function = new ArbitrageAnalysisFunction();
        KeyedProcessOperator<String, TradeEvent, TradeEvent> operator = new KeyedProcessOperator<>(function);

        // 初始化 KeyedOneInputStreamOperatorTestHarness 仿真 Keyed 流
        // 算子所需的 Key 获取逻辑为 TradeEvent::getSymbol，Key类型为 Types.STRING
        KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> testHarness =
                new KeyedOneInputStreamOperatorTestHarness<>(operator, TradeEvent::getSymbol, Types.STRING);

        testHarness.open();

        long baseTime = 1000L;

        // 1. 发送 OKX 交易事件，价格 100
        TradeEvent t1 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("100"))
                .quantity(new BigDecimal("0.1"))
                .eventTime(baseTime)
                .build();
        testHarness.processElement(t1, baseTime);

        // 2. 发送 Binance 交易事件，价格 100.05（差价 0.05% < 0.1% 阈值，不应触发套利报警）
        TradeEvent t2 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("BINANCE")
                .price(new BigDecimal("100.05"))
                .quantity(new BigDecimal("0.1"))
                .eventTime(baseTime + 1000)
                .build();
        testHarness.processElement(t2, baseTime + 1000);

        // 校验 SideOutput 在此阶段应无数据
        java.util.concurrent.ConcurrentLinkedQueue<org.apache.flink.streaming.runtime.streamrecord.StreamRecord<AlertRecord>> sideOutputs =
                testHarness.getSideOutput(ArbitrageAnalysisFunction.ARBITRAGE_ALERTS);
        Assertions.assertTrue(sideOutputs == null || sideOutputs.isEmpty());

        // 3. 发送 Bybit 交易事件，价格 100.15（相比 OKX 发生 0.15% 的差价 > 0.1% 阈值，应当触发套利报警）
        TradeEvent t3 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("BYBIT")
                .price(new BigDecimal("100.15"))
                .quantity(new BigDecimal("0.15"))
                .eventTime(baseTime + 2000)
                .build();
        testHarness.processElement(t3, baseTime + 2000);

        // 再次获取并验证 SideOutput
        sideOutputs = testHarness.getSideOutput(ArbitrageAnalysisFunction.ARBITRAGE_ALERTS);
        Assertions.assertNotNull(sideOutputs);
        Assertions.assertEquals(1, sideOutputs.size());

        AlertRecord alert = sideOutputs.iterator().next().getValue();
        Assertions.assertEquals("BTC-USDT", alert.getSymbol());
        Assertions.assertTrue(alert.getMessage().contains("套利机会"));
        // 浮点数存在精度偏差，校验差价是否约等于 0.15% 即可
        Assertions.assertEquals(0.15, alert.getChangePercent().doubleValue(), 1e-6);

        testHarness.close();
    }
}
