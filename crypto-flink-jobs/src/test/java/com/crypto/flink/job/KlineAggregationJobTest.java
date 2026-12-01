package com.crypto.flink.job;

import com.crypto.common.entity.KlineData;
import com.crypto.flink.function.KlineToKlineAggregateFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * KlineAggregationJob 级联窗口聚合核心算子单元测试类
 * 
 * <p>
 * 对 KlineToKlineAggregateFunction 进行多维度深度覆盖测试，
 * 包含正常累加、首尾边界、极值计算、多分区合并以及空值容错等情况。
 * 所有测试方法和 Javadoc 均采用中文编写。
 * </p>
 * 
 */
public class KlineAggregationJobTest {

    private KlineToKlineAggregateFunction aggregateFunction;

    @BeforeEach
    void setUp() {
        aggregateFunction = new KlineToKlineAggregateFunction();
    }

    /**
     * 测试用例 1：测试初始累加器的创建
     * 
     * <p>
     * 验证新创建的累加器中所有聚合字段均已正确初始化为零值或空状态。
     * </p>
     */
    @Test
    void testCreateAccumulator_初始化状态校验() {
        KlineToKlineAggregateFunction.Acc acc = aggregateFunction.createAccumulator();
        assertNotNull(acc, "初始累加器不能为 null");
        assertNull(acc.symbol, "初始交易对符号应为 null");
        assertEquals(BigDecimal.ZERO, acc.volume, "初始成交量应为 0");
        assertEquals(BigDecimal.ZERO, acc.quoteVolume, "初始成交额应为 0");
        assertEquals(0L, acc.trades, "初始交易笔数应为 0");
    }

    /**
     * 测试用例 2：单条 K 线数据的正常累加
     * 
     * <p>
     * 验证单条有效 K 线数据输入后，累加器的所有状态（开高低收、成交量、成交额、时间戳等）
     * 是否按契约映射。
     * </p>
     */
    @Test
    void testAdd_单条K线正常累加() {
        LocalDateTime openTime = LocalDateTime.of(2026, 5, 22, 10, 0);
        LocalDateTime closeTime = LocalDateTime.of(2026, 5, 22, 10, 1);
        
        KlineData kline = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("60000.00"))
                .high(new BigDecimal("61000.00"))
                .low(new BigDecimal("59500.00"))
                .close(new BigDecimal("60500.00"))
                .volume(new BigDecimal("2.5"))
                .quoteVolume(new BigDecimal("151250.00"))
                .trades(120)
                .openTime(openTime)
                .closeTime(closeTime)
                .build();

        KlineToKlineAggregateFunction.Acc acc = aggregateFunction.add(kline, aggregateFunction.createAccumulator());
        
        assertEquals("BTC-USDT", acc.symbol);
        assertEquals(new BigDecimal("60000.00"), acc.open);
        assertEquals(new BigDecimal("61000.00"), acc.high);
        assertEquals(new BigDecimal("59500.00"), acc.low);
        assertEquals(new BigDecimal("60500.00"), acc.close);
        assertEquals(new BigDecimal("2.5"), acc.volume);
        assertEquals(new BigDecimal("151250.00"), acc.quoteVolume);
        assertEquals(120L, acc.trades);
        assertEquals(openTime, acc.firstOpenTime);
        assertEquals(closeTime, acc.lastCloseTime);
    }

    /**
     * 测试用例 3：多条 K 线数据的时序级联聚合
     * 
     * <p>
     * 输入 3 条包含不同开高低收及成交细节的 1m K线，
     * 验证级联聚合算法能否精确提取出：
     * 1. 全局开盘价（最早 K 线的开盘价）
     * 2. 全局收盘价（最晚 K 线的收盘价）
     * 3. 全局最高价（所有 K 线中的最高点）
     * 4. 全局最低价（所有 K 线中的最低点）
     * 5. 总成交量、总成交额及交易笔数的算术累加和。
     * </p>
     */
    @Test
    void testAdd_多条K线级联聚合计算() {
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 22, 10, 0);
        
        // 第一条 K 线：开盘价 60000，局部最高 60500，局部最低 59900，收盘 60200
        KlineData k1 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("60000.00"))
                .high(new BigDecimal("60500.00"))
                .low(new BigDecimal("59900.00"))
                .close(new BigDecimal("60200.00"))
                .volume(new BigDecimal("1.0"))
                .quoteVolume(new BigDecimal("60200.00"))
                .trades(50)
                .openTime(baseTime)
                .closeTime(baseTime.plusMinutes(1))
                .build();

        // 第二条 K 线：全局最高价 61500，全局最低价 59000
        KlineData k2 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("60200.00"))
                .high(new BigDecimal("61500.00")) // 全局最高
                .low(new BigDecimal("59000.00"))  // 全局最低
                .close(new BigDecimal("61100.00"))
                .volume(new BigDecimal("2.0"))
                .quoteVolume(new BigDecimal("121000.00"))
                .trades(80)
                .openTime(baseTime.plusMinutes(1))
                .closeTime(baseTime.plusMinutes(2))
                .build();

        // 第三条 K 线：收盘价 61000（全局收盘）
        KlineData k3 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("61100.00"))
                .high(new BigDecimal("61200.00"))
                .low(new BigDecimal("60800.00"))
                .close(new BigDecimal("61000.00")) // 全局收盘
                .volume(new BigDecimal("1.5"))
                .quoteVolume(new BigDecimal("91500.00"))
                .trades(40)
                .openTime(baseTime.plusMinutes(2))
                .closeTime(baseTime.plusMinutes(3))
                .build();

        KlineToKlineAggregateFunction.Acc acc = aggregateFunction.createAccumulator();
        acc = aggregateFunction.add(k1, acc);
        acc = aggregateFunction.add(k2, acc);
        acc = aggregateFunction.add(k3, acc);

        // 验证累加状态
        assertEquals("BTC-USDT", acc.symbol, "交易对符号聚合错误");
        assertEquals(new BigDecimal("60000.00"), acc.open, "首包开盘价提取错误");
        assertEquals(new BigDecimal("61500.00"), acc.high, "全局最高价计算错误");
        assertEquals(new BigDecimal("59000.00"), acc.low, "全局最低价计算错误");
        assertEquals(new BigDecimal("61000.00"), acc.close, "尾包收盘价提取错误");
        assertEquals(new BigDecimal("4.5"), acc.volume, "成交量累加求和错误");
        assertEquals(new BigDecimal("272700.00"), acc.quoteVolume, "成交额累加求和错误");
        assertEquals(170L, acc.trades, "交易笔数累加求和错误");

        // 验证输出结果转换
        KlineData result = aggregateFunction.getResult(acc);
        assertNotNull(result);
        assertEquals("BTC-USDT", result.getSymbol());
        assertEquals(new BigDecimal("60000.00"), result.getOpen());
        assertEquals(new BigDecimal("61500.00"), result.getHigh());
        assertEquals(new BigDecimal("59000.00"), result.getLow());
        assertEquals(new BigDecimal("61000.00"), result.getClose());
        assertEquals(new BigDecimal("4.5"), result.getVolume());
        assertEquals(170, result.getTrades());
    }

    /**
     * 测试用例 4：双区累加器的物理合并机制 (Merge)
     * 
     * <p>
     * 模拟流处理的乱序或多窗口并发拉起后，
     * 将两个独立区段的累加器进行合并（如早段累加器与晚段累加器合并），
     * 验证开高低收及成交量指标在合并过程中的边界逻辑。
     * </p>
     */
    @Test
    void testMerge_两窗口累加器合并计算() {
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 22, 10, 0);

        // 窗口 A (早段)
        KlineData k1 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("60000.00"))
                .high(new BigDecimal("60500.00"))
                .low(new BigDecimal("59900.00"))
                .close(new BigDecimal("60200.00"))
                .volume(new BigDecimal("1.5"))
                .quoteVolume(new BigDecimal("90200.00"))
                .trades(60)
                .openTime(baseTime)
                .closeTime(baseTime.plusMinutes(1))
                .build();
        KlineToKlineAggregateFunction.Acc accA = aggregateFunction.add(k1, aggregateFunction.createAccumulator());

        // 窗口 B (晚段，包含最高价和最低价的剧烈波动)
        KlineData k2 = KlineData.builder().interval("1m").sourceVersion(1L)
                .symbol("BTC-USDT")
                .open(new BigDecimal("60200.00"))
                .high(new BigDecimal("62000.00")) // 全局最高
                .low(new BigDecimal("58500.00"))  // 全局最低
                .close(new BigDecimal("61500.00")) // 全局收盘
                .volume(new BigDecimal("2.5"))
                .quoteVolume(new BigDecimal("151000.00"))
                .trades(90)
                .openTime(baseTime.plusMinutes(1))
                .closeTime(baseTime.plusMinutes(2))
                .build();
        KlineToKlineAggregateFunction.Acc accB = aggregateFunction.add(k2, aggregateFunction.createAccumulator());

        // 合并 A 与 B
        KlineToKlineAggregateFunction.Acc merged = aggregateFunction.merge(accA, accB);

        assertEquals("BTC-USDT", merged.symbol);
        assertEquals(new BigDecimal("60000.00"), merged.open, "合并后开盘价提取错误");
        assertEquals(new BigDecimal("62000.00"), merged.high, "合并后最高价计算错误");
        assertEquals(new BigDecimal("58500.00"), merged.low, "合并后最低价计算错误");
        assertEquals(new BigDecimal("61500.00"), merged.close, "合并后收盘价提取错误");
        assertEquals(new BigDecimal("4.0"), merged.volume, "合并后成交量累加错误");
        assertEquals(new BigDecimal("241200.00"), merged.quoteVolume, "合并后成交额累加错误");
        assertEquals(150L, merged.trades, "合并后交易笔数累加错误");
    }

    /**
     * 测试用例 5：空值输入下的安全防御逻辑
     * 
     * <p>
     * 验证累加函数在输入 null 时明确拒绝，
     * 并完整保留原有的累加状态。
     * </p>
     */
    @Test
    void testAdd_空值输入边界容错() {
        KlineToKlineAggregateFunction.Acc acc = aggregateFunction.createAccumulator();
        // 传入 null 数据
        assertThrows(IllegalArgumentException.class, () -> aggregateFunction.add(null, acc));
        assertNull(acc.symbol, "无效输入失败前不得修改累加器");
    }
}
