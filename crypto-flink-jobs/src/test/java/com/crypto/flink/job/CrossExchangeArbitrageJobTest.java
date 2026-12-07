package com.crypto.flink.job;

import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.job.CrossExchangeArbitrageJob.ArbitrageAlert;
import com.crypto.flink.job.CrossExchangeArbitrageJob.SpreadMonitorFunction;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.api.watermark.Watermark;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CrossExchangeArbitrageJob 跨交易所套利分析核心算子单元测试类
 * 
 * <p>
 * 基于 KeyedOneInputStreamOperatorTestHarness 流测试仿真套件，验证 SpreadMonitorFunction 的业务行为：
 * 1. 当差价未达 0.3% 阈值时，即便持续满足 5 秒时间，也决不触发套利预警。
 * 2. 当差价超过 0.3% 阈值且持续达到 5 秒以上时，准确发出套利预警。
 * 3. 校验去重机制：在同一波套利区间 (Episode) 内只报警一次，防止报警消息刷屏 (alertEmittedForEpisode 去重阻断)。
 * 4. 模拟时间戳大跳跃（跳跃 10 秒以上），验证 stale 价格能够被物理清理，防止内存无限累积。
 * 所有测试方法和 Javadoc 均采用中文编写。
 * </p>
 * 
 */
public class CrossExchangeArbitrageJobTest {

    private KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, ArbitrageAlert> testHarness;

    @BeforeEach
    void setUp() throws Exception {
        testHarness = newHarness();
        testHarness.open();
    }

    @AfterEach
    void tearDown() throws Exception {
        testHarness.close();
    }

    /**
     * 测试用例 1：低价差场景
     * 
     * <p>
     * 两个交易所都有最新报价，但两者的价差百分比为 0.2%，低于 0.3% 阈值。
     * 即便持续了 5 秒以上，也绝不能输出任何套利预警。
     * </p>
     */
    @Test
    void testProcessElement_差价低于阈值不预警() throws Exception {
        long baseTime = 1000L;

        // 1. 发送 BINANCE 报价 10000
        TradeEvent t1 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("BINANCE")
                .price(new BigDecimal("10000"))
                .eventTime(baseTime)
                .build();
        testHarness.processElement(t1, baseTime);

        // 2. 发送 OKX 报价 10020 (价差 = 20 / 10000 = 0.2% < 0.3% 阈值)
        TradeEvent t2 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10020"))
                .eventTime(baseTime + 1000) // 1s 后
                .build();
        testHarness.processElement(t2, baseTime + 1000);

        // 3. 发送 OKX 报价 10020 并步进时间 6秒 (累计 7000ms)，此时持续时间虽然超过了 5 秒，但因为价差不达标，不应当输出
        TradeEvent t3 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10020"))
                .eventTime(baseTime + 6000)
                .build();
        testHarness.processElement(t3, baseTime + 6000);

        ConcurrentLinkedQueue<Object> output = testHarness.getOutput();
        // 过滤出主流输出记录
        List<ArbitrageAlert> alerts = extractAlerts(output);
        assertTrue(alerts.isEmpty(), "差价低于阈值时，不应当触发任何套利报警");
    }

    /**
     * 测试用例 2：高价差且持续超过5秒，验证成功触发报警与去重阻断
     * 
     * <p>
     * 1. 产生超过 0.3% 差价（0.4%），并且持续时间超过 5 秒，验证系统准确输出 1 条预警。
     * 2. 持续处于高价差状态，发送后续报价事件，验证在同一 Episode 中被 `alertEmittedForEpisode` 去重阻断，不重复报警。
     * </p>
     */
    @Test
    void testProcessElement_高差价持续触发与去重阻断() throws Exception {
        long baseTime = 10000L;

        // 1. BINANCE 报价 10000
        TradeEvent t1 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("BINANCE")
                .price(new BigDecimal("10000"))
                .eventTime(baseTime)
                .build();
        testHarness.processElement(t1, baseTime);

        // 2. OKX 报价 10040 (价差为 40 / 10000 = 0.4% > 0.3%)，此时差价区间刚开始，持续时间为 0，不输出
        TradeEvent t2 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10040"))
                .eventTime(baseTime + 1000) // 11000ms
                .build();
        testHarness.processElement(t2, baseTime + 1000);

        // 目前无输出
        assertTrue(extractAlerts(testHarness.getOutput()).isEmpty());

        // 3. OKX 报价 10040，时间步进至 16000ms (持续时间 = 16000 - 11000 = 5000ms，恰好满5秒)，此时应当触发一次预警
        TradeEvent t3 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10040"))
                .eventTime(baseTime + 6000) // 16000ms
                .build();
        testHarness.processElement(t3, baseTime + 6000);

        List<ArbitrageAlert> alerts = extractAlerts(testHarness.getOutput());
        assertEquals(1, alerts.size(), "满足高差价且持续达到 5 秒，应当精确触发 1 次套利报警");
        ArbitrageAlert alert = alerts.get(0);
        assertEquals("BTC-USDT", alert.getSymbol());
        assertEquals("OKX", alert.getHighExchange());
        assertEquals(10040.0, alert.getHighPrice());
        assertEquals("BINANCE", alert.getLowExchange());
        assertEquals(10000.0, alert.getLowPrice());
        assertEquals(0.004, alert.getSpreadPct(), 1e-6);

        // 4. 同一 Episode 持续处于高价差，发送后续事件 (17000ms)，验证去重
        TradeEvent t4 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10045"))
                .eventTime(baseTime + 7000) // 17000ms
                .build();
        testHarness.processElement(t4, baseTime + 7000);

        List<ArbitrageAlert> alertsAfterDuplication = extractAlerts(testHarness.getOutput());
        assertEquals(1, alertsAfterDuplication.size(), "在同一高价差区间内，后续事件应当被去重，不能重复报警");
    }

    /**
     * 测试用例 3：价格过期 (Stale Price) 清理机制
     * 
     * <p>
     * 验证当某个交易所的价格超过 10 秒 (MAX_STALE_PRICE_MS) 未更新时，
     * 该价格在下一次事件触发处理时被物理从 MapState 移除。
     * 如果此时有效价格源只剩 1 个，则无法比价，重置 Episode 状态。
     * 当其他交易所重新发送报价产生新差价时，在经历另一个 5 秒后能够再次正常预警。
     * </p>
     */
    @Test
    void testProcessElement_Stale价格物理清理与Episode状态重置() throws Exception {
        long baseTime = 10000L;

        // 1. BINANCE 报价 10000 (10000ms)
        TradeEvent t1 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("BINANCE")
                .price(new BigDecimal("10000"))
                .eventTime(baseTime)
                .build();
        testHarness.processElement(t1, baseTime);

        // 2. OKX 报价 10040 (11000ms)
        TradeEvent t2 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10040"))
                .eventTime(baseTime + 1000)
                .build();
        testHarness.processElement(t2, baseTime + 1000);

        // 3. 满足5秒 (16000ms)，触发第 1 条预警
        TradeEvent t3 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10040"))
                .eventTime(baseTime + 6000)
                .build();
        testHarness.processElement(t3, baseTime + 6000);
        assertEquals(1, extractAlerts(testHarness.getOutput()).size());

        // 4. 模拟时钟大跳跃，从上次 BINANCE 更新 (10000ms) 跳跃到 22000ms (增加了 12s > 10s stale 阈值)
        // 此时发送一笔 OKX 的新价格。由于 BINANCE 报价 stale，BINANCE 价格应在 process 时被清理，只剩 OKX。价格源 < 2，重置 episode 状态。
        TradeEvent t4 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10045"))
                .eventTime(baseTime + 12000) // 22000ms
                .build();
        testHarness.processElement(t4, baseTime + 12000);

        // 5. BINANCE 报价重新进来 10000 (23000ms)，构成新 Episode，差价 0.45% 重新触发检测
        TradeEvent t5 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("BINANCE")
                .price(new BigDecimal("10000"))
                .eventTime(baseTime + 13000) // 23000ms
                .build();
        testHarness.processElement(t5, baseTime + 13000);

        // 6. 持续达到 5s (28000ms, 即 23000 + 5000ms)，此时应当再次精准触发第 2 次预警
        TradeEvent t6 = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .price(new BigDecimal("10045"))
                .eventTime(baseTime + 18000) // 28000ms
                .build();
        testHarness.processElement(t6, baseTime + 18000);

        List<ArbitrageAlert> alerts = extractAlerts(testHarness.getOutput());
        assertEquals(2, alerts.size(), "由于 stale 机制清除并重新开启了 Episode，应当触发第 2 次报警");
    }

    @Test
    void preservesEpisodeAcrossCommitWaitAndCheckpointRestore() throws Exception {
        long start = 1_710_000_000_000L;
        testHarness.setStateTtlProcessingTime(0L);
        processQuote(testHarness, start, "BINANCE", "10000");
        processQuote(testHarness, start + 1_000L, "OKX", "10040");
        var snapshot = testHarness.snapshot(1L, 1L);

        try (var restored = newHarness()) {
            restored.initializeState(snapshot);
            restored.open();
            assertEquals(1, restored.numEventTimeTimers());
            restored.setProcessingTime(120_001L);
            restored.setStateTtlProcessingTime(120_001L);
            processQuote(restored, start + 6_000L, "OKX", "10040");
            List<ArbitrageAlert> alerts = extractAlerts(restored.getOutput());
            assertEquals(1, alerts.size());
            assertEquals(start + 6_000L, alerts.getFirst().getDetectedAt());
            assertEquals(5_000L, alerts.getFirst().getDurationMs());

            restored.setProcessingTime(240_002L);
            restored.setStateTtlProcessingTime(240_002L);
            processQuote(restored, start + 7_000L, "BINANCE", "10000");
            processQuote(restored, start + 8_000L, "OKX", "10040");
            processQuote(restored, start + 13_000L, "OKX", "10040");
            assertEquals(1, extractAlerts(restored.getOutput()).size());
            assertEquals(1, restored.numEventTimeTimers());
        }
    }

    @Test
    void cleansAtWatermarkBoundaryAndAcceptsOnlyStillFreshLateQuotes() throws Exception {
        long start = 1_710_000_000_000L;
        processQuote(testHarness, start, "BINANCE", "10000");
        processQuote(testHarness, start + 1_000L, "OKX", "10040");

        testHarness.processWatermark(new Watermark(start + 11_000L));
        assertEquals(1, testHarness.numEventTimeTimers());
        testHarness.processWatermark(new Watermark(start + 11_001L));
        assertEquals(0, testHarness.numEventTimeTimers());
        processQuote(testHarness, start + 1_000L, "OKX", "10040");
        assertEquals(0, testHarness.numEventTimeTimers());

        processQuote(testHarness, start + 2_000L, "BINANCE", "10000");
        assertEquals(1, testHarness.numEventTimeTimers());
        processQuote(testHarness, start + 12_000L, "OKX", "10040");
        processQuote(testHarness, start + 13_000L, "BINANCE", "10000");
        processQuote(testHarness, start + 17_000L, "OKX", "10040");
        List<ArbitrageAlert> alerts = extractAlerts(testHarness.getOutput());
        assertEquals(1, alerts.size());
        assertEquals(start + 17_000L, alerts.getFirst().getDetectedAt());
    }

    private static KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, ArbitrageAlert> newHarness()
            throws Exception {
        var operator = new KeyedProcessOperator<>(new SpreadMonitorFunction(0.003, 5_000L));
        return new KeyedOneInputStreamOperatorTestHarness<>(operator, TradeEvent::getSymbol, Types.STRING);
    }

    private static void processQuote(KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, ArbitrageAlert> harness,
                                     long eventTime, String exchange, String price) throws Exception {
        TradeEvent event = TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange(exchange)
                .price(new BigDecimal(price))
                .eventTime(eventTime)
                .build();
        harness.processElement(event, eventTime);
    }

    /** 从 Flink 仿真输出队列中提取主流预警。 */
    private List<ArbitrageAlert> extractAlerts(ConcurrentLinkedQueue<Object> output) {
        List<ArbitrageAlert> alerts = new ArrayList<>();
        for (Object obj : output) {
            if (obj instanceof StreamRecord<?> record) {
                if (record.getValue() instanceof ArbitrageAlert) {
                    alerts.add((ArbitrageAlert) record.getValue());
                }
            }
        }
        return alerts;
    }
}
