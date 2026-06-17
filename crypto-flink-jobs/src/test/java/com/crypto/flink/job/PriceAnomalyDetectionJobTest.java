package com.crypto.flink.job;

import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertType;
import com.crypto.flink.function.PriceChangeAccumulator;
import com.crypto.flink.function.PriceChangeCalculator;
import org.apache.flink.api.java.tuple.Tuple3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PriceAnomalyDetectionJob 价格异常检测核心算子及业务逻辑单元测试类
 * 
 * <p>
 * 深度覆盖测试包括：
 * 1. PriceChangeCalculator 初始状态校验
 * 2. 单条K线正常累加测试
 * 3. 多条K线级联变化检测累积测试
 * 4. 两窗口累加器合并计算及空值安全防御测试
 * 5. buildDeterministicAlertId 确定性预警ID的幂等性与差异性校验
 * 所有测试方法和 Javadoc 均采用中文编写。
 * </p>
 * 
 * @author Antigravity
 * @since 1.0.0
 */
public class PriceAnomalyDetectionJobTest {

    private PriceChangeCalculator calculator;

    @BeforeEach
    void setUp() {
        calculator = new PriceChangeCalculator();
    }

    /**
     * 测试用例 1：测试初始累加器的创建
     * 
     * <p>
     * 验证新创建的 PriceChangeAccumulator 的字段全部为初始的 null 值。
     * </p>
     */
    @Test
    void testCreateAccumulator_初始化状态校验() {
        PriceChangeAccumulator acc = calculator.createAccumulator();
        assertNotNull(acc, "累加器实例不能为 null");
        assertNull(acc.getSymbol(), "初始交易对符号应为 null");
        assertNull(acc.getFirstKline(), "初始第一条 K 线应为 null");
        assertNull(acc.getLastKline(), "初始最后一条 K 线应为 null");
    }

    /**
     * 测试用例 2：单条 K 线数据的累加
     * 
     * <p>
     * 验证单条有效 K 线数据输入后，累加器的 symbol、firstKline 和 lastKline 均正确记录。
     * </p>
     */
    @Test
    void testAdd_单条K线累加() {
        LocalDateTime openTime = LocalDateTime.of(2026, 5, 22, 10, 0);
        LocalDateTime closeTime = LocalDateTime.of(2026, 5, 22, 10, 1);
        
        KlineData kline = KlineData.builder()
                .symbol("ETH-USDT")
                .open(new BigDecimal("3000.00"))
                .high(new BigDecimal("3100.00"))
                .low(new BigDecimal("2950.00"))
                .close(new BigDecimal("3050.00"))
                .volume(new BigDecimal("10.5"))
                .trades(200)
                .openTime(openTime)
                .closeTime(closeTime)
                .build();

        PriceChangeAccumulator acc = calculator.createAccumulator();
        acc = calculator.add(kline, acc);

        assertEquals("ETH-USDT", acc.getSymbol());
        assertEquals(kline, acc.getFirstKline(), "第一条 K 线应当等于输入 K 线");
        assertEquals(kline, acc.getLastKline(), "最后一条 K 线应当等于输入 K 线");

        // 验证 getResult 结构
        Tuple3<String, KlineData, KlineData> result = calculator.getResult(acc);
        assertEquals("ETH-USDT", result.f0);
        assertEquals(kline, result.f1);
        assertEquals(kline, result.f2);
    }

    /**
     * 测试用例 3：多条 K 线数据的变化累积
     * 
     * <p>
     * 输入两条 K 线，验证 firstKline 保持为第一条，lastKline 始终更新为最新一条。
     * </p>
     */
    @Test
    void testAdd_多条K线级联更新() {
        LocalDateTime openTime1 = LocalDateTime.of(2026, 5, 22, 10, 0);
        LocalDateTime closeTime1 = LocalDateTime.of(2026, 5, 22, 10, 1);
        KlineData k1 = KlineData.builder()
                .symbol("ETH-USDT")
                .open(new BigDecimal("3000.00"))
                .close(new BigDecimal("3050.00"))
                .openTime(openTime1)
                .closeTime(closeTime1)
                .build();

        LocalDateTime openTime2 = LocalDateTime.of(2026, 5, 22, 10, 1);
        LocalDateTime closeTime2 = LocalDateTime.of(2026, 5, 22, 10, 2);
        KlineData k2 = KlineData.builder()
                .symbol("ETH-USDT")
                .open(new BigDecimal("3050.00"))
                .close(new BigDecimal("3200.00"))
                .openTime(openTime2)
                .closeTime(closeTime2)
                .build();

        PriceChangeAccumulator acc = calculator.createAccumulator();
        acc = calculator.add(k1, acc);
        acc = calculator.add(k2, acc);

        assertEquals("ETH-USDT", acc.getSymbol());
        assertEquals(k1, acc.getFirstKline(), "第一条 K 线应该依然是 k1");
        assertEquals(k2, acc.getLastKline(), "最后一条 K 线应该更新为 k2");

        Tuple3<String, KlineData, KlineData> result = calculator.getResult(acc);
        assertEquals("ETH-USDT", result.f0);
        assertEquals(k1, result.f1);
        assertEquals(k2, result.f2);
    }

    /**
     * 测试用例 4：两窗口累加器合并计算及边界情况
     * 
     * <p>
     * 模拟乱序流或多分区并发，将两个独立的累加器进行 merge。
     * 验证其能正确按时间戳前后来决定合并后的 firstKline 和 lastKline。
     * </p>
     */
    @Test
    void testMerge_两窗口累加器物理合并() {
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 22, 10, 0);

        // 累加器 A (早段)
        KlineData k1 = KlineData.builder()
                .symbol("ETH-USDT")
                .open(new BigDecimal("3000.00"))
                .close(new BigDecimal("3050.00"))
                .openTime(baseTime)
                .closeTime(baseTime.plusMinutes(1))
                .build();
        PriceChangeAccumulator accA = calculator.add(k1, calculator.createAccumulator());

        // 累加器 B (晚段)
        KlineData k2 = KlineData.builder()
                .symbol("ETH-USDT")
                .open(new BigDecimal("3050.00"))
                .close(new BigDecimal("3200.00"))
                .openTime(baseTime.plusMinutes(1))
                .closeTime(baseTime.plusMinutes(2))
                .build();
        PriceChangeAccumulator accB = calculator.add(k2, calculator.createAccumulator());

        // A 与 B 合并
        PriceChangeAccumulator merged = calculator.merge(accA, accB);

        assertEquals("ETH-USDT", merged.getSymbol());
        assertEquals(k1, merged.getFirstKline(), "合并后的最早 K 线应为 k1");
        assertEquals(k2, merged.getLastKline(), "合并后的最新 K 线应为 k2");

        // 反过来，B 与 A 合并，也应得到相同时间序的结果
        PriceChangeAccumulator mergedReverse = calculator.merge(accB, accA);
        assertEquals("ETH-USDT", mergedReverse.getSymbol());
        assertEquals(k1, mergedReverse.getFirstKline(), "反向合并后的最早 K 线也应为 k1");
        assertEquals(k2, mergedReverse.getLastKline(), "反向合并后的最新 K 线也应为 k2");
    }

    /**
     * 测试用例 5：空值输入的容错安全性
     * 
     * <p>
     * 验证 calculator.add 在输入 null K 线时的容错，
     * 以及 calculator.merge 在遇到空累加器时的防御性退回。
     * </p>
     */
    @Test
    void testAddAndMerge_空值安全防御() {
        PriceChangeAccumulator acc = calculator.createAccumulator();
        
        // 1. add(null)
        PriceChangeAccumulator addResult = calculator.add(null, acc);
        assertSame(acc, addResult, "add 传入 null 时必须直接返回原累加器");

        // 2. merge 包含空累加器
        PriceChangeAccumulator accWithData = calculator.add(
                KlineData.builder().symbol("ETH-USDT").openTime(LocalDateTime.now()).closeTime(LocalDateTime.now()).build(),
                calculator.createAccumulator()
        );

        PriceChangeAccumulator mergeResult1 = calculator.merge(acc, accWithData);
        assertSame(accWithData, mergeResult1, "与空累加器合并时应返回非空累加器");

        PriceChangeAccumulator mergeResult2 = calculator.merge(accWithData, acc);
        assertSame(accWithData, mergeResult2, "与空累加器合并时应返回非空累加器");
    }

    /**
     * 测试用例 6：测试确定性预警ID的幂等性与唯一性
     * 
     * <p>
     * 校验 buildDeterministicAlertId 的计算正确性：
     * 1. 相同参数输入必须生成 100% 相同的 ID (Idempotent 幂等性)
     * 2. 不同时间、不同币种或不同波动类型生成不同 ID (Avoid Collisions 冲突防御)
     * </p>
     */
    @Test
    void testBuildDeterministicAlertId_确定性哈希ID校验() {
        String symbol = "BTC-USDT";
        AlertType type = AlertType.PRICE_SPIKE;
        String window = "5m";
        LocalDateTime triggerTime = LocalDateTime.of(2026, 5, 22, 10, 0, 0);

        // 1. 幂等性验证
        String id1 = PriceAnomalyDetectionJob.buildDeterministicAlertId(symbol, type, window, triggerTime);
        String id2 = PriceAnomalyDetectionJob.buildDeterministicAlertId(symbol, type, window, triggerTime);
        assertNotNull(id1);
        assertEquals(id1, id2, "相同参数多次调用生成的 ID 必须完全一致，确保幂等");

        // 2. 差异性验证 - 触发时间微调
        LocalDateTime triggerTimeDiff = LocalDateTime.of(2026, 5, 22, 10, 0, 1);
        String idDiffTime = PriceAnomalyDetectionJob.buildDeterministicAlertId(symbol, type, window, triggerTimeDiff);
        assertNotEquals(id1, idDiffTime, "不同触发时间的预警 ID 应当不同");

        // 3. 差异性验证 - 交易对不同
        String idDiffSymbol = PriceAnomalyDetectionJob.buildDeterministicAlertId("ETH-USDT", type, window, triggerTime);
        assertNotEquals(id1, idDiffSymbol, "不同交易对符号的预警 ID 应当不同");

        // 4. 差异性验证 - 预警类型不同
        String idDiffType = PriceAnomalyDetectionJob.buildDeterministicAlertId(symbol, AlertType.PRICE_DROP, window, triggerTime);
        assertNotEquals(id1, idDiffType, "不同预警类型的预警 ID 应当不同");
    }

    @Test
    void testAdaptiveThreshold_同价差低波动触发高波动不触发() {
        KlineData first = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("100.00"))
                .build();
        KlineData last = KlineData.builder()
                .symbol("BTC-USDT")
                .close(new BigDecimal("101.80"))
                .build();

        assertTrue(PriceAnomalyDetectionJob.shouldTriggerPriceChange(first, last, 0.10, 2.0, true),
                "低 realized vol 下阈值应收紧，1.8% 价差应触发");
        assertFalse(PriceAnomalyDetectionJob.shouldTriggerPriceChange(first, last, 4.00, 2.0, true),
                "高 realized vol 下阈值应放宽，同样 1.8% 价差不应触发");
    }

    @Test
    void testAdaptiveThreshold_关闭开关回退静态阈值() {
        KlineData first = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("100.00"))
                .build();
        KlineData last = KlineData.builder()
                .symbol("BTC-USDT")
                .close(new BigDecimal("101.80"))
                .build();

        assertFalse(PriceAnomalyDetectionJob.shouldTriggerPriceChange(first, last, 0.10, 2.0, false),
                "feature flag 关闭后应回退静态 2% 阈值");
    }
}
