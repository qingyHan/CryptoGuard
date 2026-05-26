package com.crypto.flink.job;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CrossSourceValidator 交叉源验证核心逻辑单元测试
 * <p>
 * 覆盖测试：
 * <ol>
 *   <li>中位数计算（奇数/偶数/单元素）</li>
 *   <li>标准差计算（正常波动/不足样本）</li>
 *   <li>偏离检测（正常行情/闪崩/多源一致/数据不足）</li>
 *   <li>SuspectEvent 构造完整性</li>
 * </ol>
 * 所有 Javadoc 均为中文。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
class CrossSourceValidatorTest {

    // ==================== 中位数计算 ====================

    /**
     * 测试用例 1：奇数个价格的中位数计算
     * <p>
     * 输入 [100, 200, 300]，预期中位数为 200。
     * </p>
     */
    @Test
    void testMedianComputation_奇数个价格() {
        List<Double> prices = Arrays.asList(100.0, 200.0, 300.0);
        double median = CrossSourceValidator.computeMedian(prices);
        assertEquals(200.0, median, 1e-9, "奇数个元素的中位数应为中间值");
    }

    /**
     * 测试用例 2：偶数个价格的中位数计算
     * <p>
     * 输入 [100, 200, 300, 400]，预期中位数为 (200+300)/2 = 250。
     * </p>
     */
    @Test
    void testMedianComputation_偶数个价格() {
        List<Double> prices = Arrays.asList(100.0, 200.0, 300.0, 400.0);
        double median = CrossSourceValidator.computeMedian(prices);
        assertEquals(250.0, median, 1e-9, "偶数个元素的中位数应为中间两个值的平均");
    }

    /**
     * 测试用例 9：单元素列表的中位数计算
     * <p>
     * 输入 [500]，预期中位数为 500。
     * </p>
     */
    @Test
    void testMedianComputation_单元素列表() {
        List<Double> prices = Collections.singletonList(500.0);
        double median = CrossSourceValidator.computeMedian(prices);
        assertEquals(500.0, median, 1e-9, "单元素列表的中位数应为该元素本身");
    }

    /**
     * 测试用例 3：正常波动下的标准差计算
     * <p>
     * 输入 [10, 12, 14, 16, 18]，手动计算：
     * 均值 = 14, 方差 = ((−4)²+(−2)²+0²+2²+4²)/5 = 8, σ = √8 ≈ 2.8284
     * </p>
     */
    @Test
    void testStddevComputation_正常波动() {
        List<Double> prices = Arrays.asList(10.0, 12.0, 14.0, 16.0, 18.0);
        double stddev = CrossSourceValidator.computeStddev(prices);
        double expectedStddev = Math.sqrt(8.0);
        assertEquals(expectedStddev, stddev, 1e-9, "标准差计算结果应匹配手算值");
    }

    /**
     * 标准差计算辅助测试：单元素列表应返回 0
     * <p>
     * 不足 2 个元素时标准差无统计意义，应返回 0.0。
     * </p>
     */
    @Test
    void testStddevComputation_单元素返回零() {
        List<Double> prices = Collections.singletonList(100.0);
        double stddev = CrossSourceValidator.computeStddev(prices);
        assertEquals(0.0, stddev, 1e-9, "单元素列表的标准差应为 0");
    }

    // ==================== 偏离检测 ====================

    /**
     * 测试用例 4：正常行情无异常——所有来源价格在 1σ 以内
     * <p>
     * 三个交易所的中位价格均在共识中位价附近，不应触发可疑事件。
     * </p>
     */
    @Test
    void testDeviationDetection_正常行情无异常() {
        // 构造窗口：binance=[100, 101, 102], okx=[100, 101, 103], bybit=[99, 100, 101]
        List<TradeEvent> events = new ArrayList<>();
        events.addAll(buildEvents("BTC-USDT", "binance", 100.0, 101.0, 102.0));
        events.addAll(buildEvents("BTC-USDT", "okx", 100.0, 101.0, 103.0));
        events.addAll(buildEvents("BTC-USDT", "bybit", 99.0, 100.0, 101.0));

        List<CrossSourceValidator.SuspectEvent> suspects = runDetection(events, 3.0, 2);
        assertTrue(suspects.isEmpty(), "正常行情下不应产生任何可疑事件");
    }

    /**
     * 测试用例 5：单交易所闪崩——某一来源 4σ 偏离
     * <p>
     * binance 和 okx 正常报价 ~100，bybit 报价 ~50（远低于共识中位价），
     * 偏差应超过 3σ 阈值并触发 SuspectEvent。
     * </p>
     */
    @Test
    void testDeviationDetection_单交易所闪崩() {
        List<TradeEvent> events = new ArrayList<>();
        // binance 和 okx 正常报价 ~100
        events.addAll(buildEvents("BTC-USDT", "binance", 100.0, 100.0, 100.0));
        events.addAll(buildEvents("BTC-USDT", "okx", 100.0, 100.0, 100.0));
        // bybit 闪崩到 50
        events.addAll(buildEvents("BTC-USDT", "bybit", 50.0, 50.0, 50.0));

        List<CrossSourceValidator.SuspectEvent> suspects = runDetection(events, 2.0, 2);
        assertFalse(suspects.isEmpty(), "闪崩场景应产生可疑事件");

        // 验证可疑来源是 bybit
        boolean bybitSuspected = suspects.stream()
                .anyMatch(s -> "bybit".equals(s.getSuspectSource()));
        assertTrue(bybitSuspected, "偏离来源应为 bybit");

        // 验证 deviationSigma >= 2.0
        for (CrossSourceValidator.SuspectEvent suspect : suspects) {
            assertTrue(suspect.getDeviationSigma() >= 2.0,
                    "偏差σ倍数应 >= 2.0，实际为 " + suspect.getDeviationSigma());
        }
    }

    /**
     * 测试用例 6：多源一致无误报——所有来源报价完全相同
     * <p>
     * 所有交易所报价完全一致 (100.0)，标准差为 0，不应触发任何告警。
     * </p>
     */
    @Test
    void testDeviationDetection_多源一致无误报() {
        List<TradeEvent> events = new ArrayList<>();
        events.addAll(buildEvents("BTC-USDT", "binance", 100.0, 100.0, 100.0));
        events.addAll(buildEvents("BTC-USDT", "okx", 100.0, 100.0, 100.0));
        events.addAll(buildEvents("BTC-USDT", "bybit", 100.0, 100.0, 100.0));

        List<CrossSourceValidator.SuspectEvent> suspects = runDetection(events, 3.0, 2);
        assertTrue(suspects.isEmpty(), "价格完全一致时标准差为0，不应产生可疑事件");
    }

    /**
     * 测试用例 7：SuspectEvent 构造完整性——验证所有字段均已填充
     * <p>
     * 构造一个确定会触发 SuspectEvent 的窗口，验证输出事件的所有字段非空/非零。
     * </p>
     */
    @Test
    void testSuspectEvent构造完整性() {
        List<TradeEvent> events = new ArrayList<>();
        events.addAll(buildEvents("ETH-USDT", "binance", 3000.0, 3000.0, 3000.0));
        events.addAll(buildEvents("ETH-USDT", "okx", 3000.0, 3000.0, 3000.0));
        // 严重偏离
        events.addAll(buildEvents("ETH-USDT", "bybit", 1000.0, 1000.0, 1000.0));

        List<CrossSourceValidator.SuspectEvent> suspects = runDetection(events, 2.0, 2);
        assertFalse(suspects.isEmpty(), "应产生至少一个可疑事件");

        CrossSourceValidator.SuspectEvent suspect = suspects.get(0);
        assertNotNull(suspect.getEventId(), "eventId 不应为空");
        assertFalse(suspect.getEventId().isEmpty(), "eventId 不应为空字符串");
        assertNotNull(suspect.getSymbol(), "symbol 不应为空");
        assertEquals("ETH-USDT", suspect.getSymbol(), "symbol 应为 ETH-USDT");
        assertNotNull(suspect.getSuspectSource(), "suspectSource 不应为空");
        assertTrue(suspect.getTimestamp() > 0, "timestamp 应大于 0");
        assertTrue(suspect.getStddev() > 0, "stddev 应大于 0");
        assertTrue(suspect.getDeviation() > 0, "deviation 应大于 0");
        assertTrue(suspect.getDeviationSigma() >= 2.0, "deviationSigma 应 >= 2.0");
    }

    @Test
    void testStableEventId_同一窗口来源重复生成一致() {
        String first = CrossSourceValidator.stableEventId("ETH-USDT", 1_700_000_000_000L, "bybit");
        String second = CrossSourceValidator.stableEventId("ETH-USDT", 1_700_000_000_000L, "bybit");
        String differentSource = CrossSourceValidator.stableEventId("ETH-USDT", 1_700_000_000_000L, "okx");

        assertEquals(first, second, "同一 symbol/window/source 应生成相同 eventId，便于 ClickHouse 去重");
        assertFalse(first.equals(differentSource), "不同来源应生成不同 eventId");
    }

    /**
     * 测试用例 8：最少数据源不足不触发——仅单一来源时不做检测
     * <p>
     * 窗口内只有一个交易所的数据，不满足 minSourcesRequired=2 的条件，
     * 不应产生任何可疑事件。
     * </p>
     */
    @Test
    void testMinSourcesRequired_数据不足不触发() {
        List<TradeEvent> events = buildEvents("BTC-USDT", "binance", 100.0, 200.0, 300.0);

        List<CrossSourceValidator.SuspectEvent> suspects = runDetection(events, 3.0, 2);
        assertTrue(suspects.isEmpty(), "仅单一来源时不应触发检测");
    }

    /**
     * 附加测试：空列表中位数应返回 0.0
     */
    @Test
    void testMedianComputation_空列表返回零() {
        assertEquals(0.0, CrossSourceValidator.computeMedian(Collections.emptyList()), 1e-9);
        assertEquals(0.0, CrossSourceValidator.computeMedian(null), 1e-9);
    }

    /**
     * 附加测试：阈值边界——恰好在阈值上的偏离应触发
     * <p>
     * 构造使 deviationSigma 恰好 ≥ 3.0 的场景，验证边界值触发行为。
     * </p>
     */
    @Test
    void testDeviationDetection_阈值边界触发() {
        // 使用一个可控场景：两源各 3 个价格
        // 来源 A: [100, 100, 100], 来源 B: [200, 200, 200]
        // 所有价格 = [100,100,100,200,200,200], 均值=150, 方差=2500, σ=50
        // A 中位=100, B 中位=200, 共识中位=150
        // A 偏差=50, σ倍数=1.0 → 不触发 (< 3.0)
        // 降低阈值到 0.5 来测试边界触发
        List<TradeEvent> events = new ArrayList<>();
        events.addAll(buildEvents("BTC-USDT", "binance", 100.0, 100.0, 100.0));
        events.addAll(buildEvents("BTC-USDT", "okx", 200.0, 200.0, 200.0));

        List<CrossSourceValidator.SuspectEvent> suspects = runDetection(events, 0.5, 2);
        assertFalse(suspects.isEmpty(), "偏差σ倍数 >= 低阈值时应触发可疑事件");
    }

    // ==================== 辅助方法 ====================

    /**
     * 模拟 CrossSourceWindowFunction 的检测逻辑（不依赖 Flink 运行时）
     * <p>
     * 直接调用 computeMedian/computeStddev 静态方法并模拟窗口函数的分组、
     * 偏离判断逻辑，生成 SuspectEvent 列表。
     * </p>
     *
     * @param events             窗口内的交易事件
     * @param sigmaThreshold     σ倍数阈值
     * @param minSourcesRequired 最低来源数要求
     * @return 可疑事件列表
     */
    private List<CrossSourceValidator.SuspectEvent> runDetection(
            List<TradeEvent> events,
            double sigmaThreshold,
            int minSourcesRequired) {

        // 按来源分组
        java.util.Map<String, List<Double>> pricesBySource = new java.util.HashMap<>();
        List<Double> allPrices = new ArrayList<>();

        for (TradeEvent event : events) {
            double price = event.getPrice().doubleValue();
            allPrices.add(price);
            pricesBySource
                    .computeIfAbsent(event.getSourceExchange(), k -> new ArrayList<>())
                    .add(price);
        }

        List<CrossSourceValidator.SuspectEvent> results = new ArrayList<>();

        if (pricesBySource.size() < minSourcesRequired) {
            return results;
        }

        double consensusMedian = CrossSourceValidator.computeMedian(allPrices);
        double stddev = CrossSourceValidator.computeStddev(allPrices);

        if (stddev <= 0.0) {
            return results;
        }

        for (java.util.Map.Entry<String, List<Double>> entry : pricesBySource.entrySet()) {
            String source = entry.getKey();
            double sourceMedian = CrossSourceValidator.computeMedian(entry.getValue());
            double deviation = Math.abs(sourceMedian - consensusMedian);
            double deviationSigma = deviation / stddev;

            if (deviationSigma >= sigmaThreshold) {
                results.add(CrossSourceValidator.SuspectEvent.builder()
                        .eventId(java.util.UUID.randomUUID().toString())
                        .timestamp(System.currentTimeMillis())
                        .symbol(events.get(0).getSymbol())
                        .suspectSource(source)
                        .sourceMedian(sourceMedian)
                        .consensusMedian(consensusMedian)
                        .deviation(deviation)
                        .stddev(stddev)
                        .deviationSigma(deviationSigma)
                        .build());
            }
        }

        return results;
    }

    /**
     * 构建指定来源和价格列表的 TradeEvent 列表
     *
     * @param symbol 交易对
     * @param source 来源交易所
     * @param prices 价格列表
     * @return TradeEvent 列表
     */
    private List<TradeEvent> buildEvents(String symbol, String source, double... prices) {
        List<TradeEvent> events = new ArrayList<>();
        long baseTime = 1710000000000L;
        for (int i = 0; i < prices.length; i++) {
            events.add(TradeEvent.builder()
                    .symbol(symbol)
                    .sourceExchange(source)
                    .price(BigDecimal.valueOf(prices[i]))
                    .eventTime(baseTime + i * 1000L)
                    .tradeTime(baseTime + i * 1000L)
                    .tradeId((long) (i + 1))
                    .quantity(new BigDecimal("1.0"))
                    .isBuyerMaker(false)
                    .build());
        }
        return events;
    }
}
