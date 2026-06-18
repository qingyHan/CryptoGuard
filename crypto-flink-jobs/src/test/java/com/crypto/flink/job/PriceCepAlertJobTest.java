package com.crypto.flink.job;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.apache.flink.cep.pattern.conditions.IterativeCondition;
import org.apache.flink.cep.PatternSelectFunction;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PriceCepAlertJobTest {

    @Test
    void testBreakoutSelectFunction_risingPattern() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildBreakoutSelectFunction(2.0);

        KlineData k1 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .close(new BigDecimal("101"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();
        KlineData k2 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("101"))
                .close(new BigDecimal("102"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 1))
                .build();
        KlineData k3 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("102"))
                .close(new BigDecimal("103"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 2))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("seq", Arrays.asList(k1, k2, k3));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.PRICE_SPIKE, alert.getAlertType());
        // changePct = (103 - 100) / 100 * 100 = 3.0%
        assertEquals(new BigDecimal("3.00"), alert.getChangePercent());
        assertEquals(AlertSeverity.MEDIUM, alert.getSeverity()); // changePercent=3% -> Medium
        assertTrue(alert.getMessage().contains("突破上涨"));
    }

    @Test
    void testBreakoutSelectFunction_fallingPattern() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildBreakoutSelectFunction(2.0);

        KlineData k1 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .close(new BigDecimal("99"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();
        KlineData k2 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("99"))
                .close(new BigDecimal("98"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 1))
                .build();
        KlineData k3 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("98"))
                .close(new BigDecimal("97"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 2))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("seq", Arrays.asList(k1, k2, k3));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.PRICE_DROP, alert.getAlertType());
        // changePct = (97 - 100) / 100 * 100 = -3.0%
        assertEquals(new BigDecimal("-3.00"), alert.getChangePercent());
        assertTrue(alert.getMessage().contains("持续下跌"));
    }

    @Test
    void testVolatilitySelectFunction() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildVolatilitySelectFunction();

        KlineData k = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .high(new BigDecimal("104"))
                .low(new BigDecimal("100"))
                .close(new BigDecimal("103"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("spike", Arrays.asList(k));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.VOLATILITY_ANOMALY, alert.getAlertType());
        // amplitude = (104 - 100) / 100 * 100 = 4.0%
        assertEquals(new BigDecimal("4.00"), alert.getChangePercent());
        assertEquals(AlertSeverity.HIGH, alert.getSeverity()); // amplitude = 4% -> amplitude >= 5 is CRITICAL, else HIGH
    }

    @Test
    void testVolatilitySelectFunction_adaptiveThresholdFiltersHighVolatilityBorderlineSpike() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn =
                PriceCepAlertJob.buildVolatilitySelectFunction(3.0, true);

        KlineData k = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .high(new BigDecimal("104"))
                .low(new BigDecimal("100"))
                .close(new BigDecimal("103"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("spike", Arrays.asList(k));

        AlertRecord alert = selectFn.select(patternMap);
        assertNull(alert);
    }

    @Test
    void testVolumeSelectFunction() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildVolumeSelectFunction(3.0);

        KlineData prev = KlineData.builder()
                .symbol("BTC_USDT")
                .volume(new BigDecimal("100"))
                .build();
        KlineData current = KlineData.builder()
                .symbol("BTC_USDT")
                .volume(new BigDecimal("350"))
                .close(new BigDecimal("50000"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("prev", Arrays.asList(prev));
        patternMap.put("current", Arrays.asList(current));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.VOLUME_ANOMALY, alert.getAlertType());
        // ratio = 350 / 100 = 3.5
        assertEquals(new BigDecimal("3.50"), alert.getChangePercent());
        assertEquals(AlertSeverity.HIGH, alert.getSeverity()); // ratio = 3.5 -> ratio >= 5 is CRITICAL, else HIGH
    }

    /**
     * 测试用例 5：测试突破规则 (Breakout) 的 IterativeCondition 连续单调性匹配与断流保护
     * 
     * <p>
     * 通过反射提取 breakoutPattern 中底层的 IterativeCondition，并使用 Mockito 模拟已匹配的历史 K 线事件队列：
     * 1. 验证第 1 根 K 线无条件放行（返回 true）。
     * 2. 验证第 2 根 K 线无条件放行以确立方向（返回 true）。
     * 3. 验证第 3 根 K 线在方向一致时放行（返回 true），持平或反向时进行断流保护（返回 false）。
     * </p>
     */
    @Test
    void testBreakoutPattern_IterativeCondition单调性匹配与断流保护() throws Exception {
        org.apache.flink.cep.pattern.Pattern<KlineData, ?> pattern = PriceCepAlertJob.buildBreakoutPattern();
        
        // 使用反射强行获取 Pattern 类内部私有的 condition 成员变量
        java.lang.reflect.Field field = org.apache.flink.cep.pattern.Pattern.class.getDeclaredField("condition");
        field.setAccessible(true);
        Object conditionObj = field.get(pattern);
        
        assertNotNull(conditionObj, "Pattern 中的 Condition 不能为空");
        assertTrue(conditionObj instanceof IterativeCondition<?>,
                "提取出来的 Condition 必须为 IterativeCondition 实例");

        KlineConditionContext context = new KlineConditionContext();

        // 1. 输入第 1 根 K 线：此时 seq 队列为空，应当返回 true (放行)
        context.setSequence(List.of());
        KlineData k1 = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("100.00"))
                .close(new BigDecimal("101.00"))
                .build();
        assertTrue(filterCondition(conditionObj, k1, context), "第 1 根 K 线应当直接放行");

        // 2. 输入第 2 根 K 线：此时 seq 队列中有 k1，应当返回 true (建立方向)
        context.setSequence(List.of(k1));
        KlineData k2 = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("101.00"))
                .close(new BigDecimal("102.00"))
                .build();
        assertTrue(filterCondition(conditionObj, k2, context), "第 2 根 K 线应当放行以确立单调上涨方向");

        // 3. 输入第 3 根 K 线，此时 seq 队列中已有 k1 和 k2：
        context.setSequence(Arrays.asList(k1, k2));

        // 场景 A：方向一致连续单调上涨 (100 -> 101 -> 102 -> 103)，应当返回 true
        KlineData k3Rising = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("102.00"))
                .close(new BigDecimal("103.00"))
                .build();
        assertTrue(filterCondition(conditionObj, k3Rising, context), "第 3 根 K 线方向一致单调上涨，应当放行");

        // 场景 B：价格平盘，没有方向波动 (102 -> 102)，应当返回 false (断流保护)
        KlineData k3Flat = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("102.00"))
                .close(new BigDecimal("102.00"))
                .build();
        assertFalse(filterCondition(conditionObj, k3Flat, context), "平盘价格不属于单调区间，应当被过滤拦截");

        // 场景 C：价格突然反向下跌，破坏单调上涨 (102 -> 101.5)，应当返回 false (断流保护)
        KlineData k3Falling = KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal("102.00"))
                .close(new BigDecimal("101.50"))
                .build();
        assertFalse(filterCondition(conditionObj, k3Falling, context), "价格反转破坏单调上涨趋势，应当触发断流保护拦截");
    }

    private static boolean filterCondition(Object condition, KlineData value, IterativeCondition.Context<KlineData> context)
            throws Exception {
        for (Method method : condition.getClass().getMethods()) {
            if ("filter".equals(method.getName()) && method.getParameterCount() == 2) {
                return (Boolean) method.invoke(condition, value, context);
            }
        }
        fail("未找到 IterativeCondition.filter 方法");
        return false;
    }

    private static final class KlineConditionContext implements IterativeCondition.Context<KlineData> {
        private Iterable<KlineData> sequence = List.of();

        void setSequence(Iterable<KlineData> sequence) {
            this.sequence = sequence;
        }

        @Override
        public Iterable<KlineData> getEventsForPattern(String name) {
            return "seq".equals(name) ? sequence : List.of();
        }

        @Override
        public long timestamp() {
            return 0L;
        }

        @Override
        public long currentProcessingTime() {
            return 0L;
        }
    }
}
