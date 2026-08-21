package com.crypto.cognition.cep;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static com.crypto.cognition.testsupport.MockitoGenericSupport.anyRowMapper;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * CepRuleDryRunService 核心指标模拟器测试类。
 * 精确回放 1m K线，模拟 NFA 状态转移、双步消抖以及滑动窗口下的告警诊断策略。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@DisplayName("CepRuleDryRunService — CEP 30天历史回放诊断器")
class CepRuleDryRunServiceTest {

    private JdbcTemplate clickHouseJdbcTemplate;
    private ObjectMapper objectMapper;
    private CepRuleDryRunService dryRunService;

    @BeforeEach
    void setUp() {
        clickHouseJdbcTemplate = Mockito.mock(JdbcTemplate.class);
        objectMapper = new ObjectMapper();
        dryRunService = new CepRuleDryRunService(clickHouseJdbcTemplate, objectMapper);
    }

    /**
     * 动态生成内部私有 SimKline 实例的射频辅助方法
     */
    private Object createMockKline(String symbol, LocalDateTime openTime, double open, double high, double low, double close, double volume) throws Exception {
        Class<?> clazz = Class.forName("com.crypto.cognition.cep.CepRuleDryRunService$SimKline");
        Constructor<?> ctor = clazz.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object k = ctor.newInstance();

        Method setSymbol = clazz.getDeclaredMethod("setSymbol", String.class);
        Method setOpenTime = clazz.getDeclaredMethod("setOpenTime", LocalDateTime.class);
        Method setOpen = clazz.getDeclaredMethod("setOpen", BigDecimal.class);
        Method setHigh = clazz.getDeclaredMethod("setHigh", BigDecimal.class);
        Method setLow = clazz.getDeclaredMethod("setLow", BigDecimal.class);
        Method setClose = clazz.getDeclaredMethod("setClose", BigDecimal.class);
        Method setVolume = clazz.getDeclaredMethod("setVolume", BigDecimal.class);

        setSymbol.invoke(k, symbol);
        setOpenTime.invoke(k, openTime);
        setOpen.invoke(k, BigDecimal.valueOf(open));
        setHigh.invoke(k, BigDecimal.valueOf(high));
        setLow.invoke(k, BigDecimal.valueOf(low));
        setClose.invoke(k, BigDecimal.valueOf(close));
        setVolume.invoke(k, BigDecimal.valueOf(volume));

        return k;
    }

    @Test
    @DisplayName("dryRun — 单步价格判定 (PRICE_ABOVE)")
    void testSingleStepPriceAbove() throws Exception {
        // 规则 JSON：当 BTC 价格突破 65000 时触发
        String compiledRuleJson = "{\n" +
                "  \"ruleName\": \"BTC突破65000高位\",\n" +
                "  \"symbol\": \"BTCUSDT\",\n" +
                "  \"windowSizeMinutes\": 10,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"PRICE_ABOVE\",\n" +
                "      \"operator\": \"GREATER_THAN\",\n" +
                "      \"value\": \"65000\"\n" +
                "    }\n" +
                "  ]\n" +
                "}";

        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 21, 10, 0, 0);

        List<Object> mockKlines = new ArrayList<>();
        // 第 1 分钟: 64900 (未突破)
        mockKlines.add(createMockKline("BTCUSDT", baseTime, 64800, 64950, 64750, 64900, 10.0));
        // 第 2 分钟: 65100 (突破!)
        mockKlines.add(createMockKline("BTCUSDT", baseTime.plusMinutes(1), 64900, 65200, 64850, 65100, 12.0));

        when(clickHouseJdbcTemplate.query(anyString(), anyRowMapper(), any(), any(), any()))
                .thenReturn(mockKlines);

        CepRuleDryRunService.CepDryRunResult result = dryRunService.dryRun(compiledRuleJson);

        assertNotNull(result);
        assertEquals("BTCUSDT", result.getSymbol());
        assertEquals("BTC突破65000高位", result.getRuleName());
        assertEquals(1, result.getTotalTriggers(), "应该成功触发 1 次价格突破");
        assertEquals("2026-05-21 10:01:00", result.getMatchedTimes().get(0));
        assertEquals("DETERMINISTIC_TWO_STEP_APPROXIMATION", result.getEngine());
        assertEquals(2, result.getSampleBars());
        assertEquals(3, result.getLimitations().size());
    }

    @Test
    @DisplayName("dryRun — 双步时序复杂事件链触发 (VOLUME_ANOMALY 异常放量 -> PRICE_SPIKE 价格暴涨)")
    void testTwoStepSequenceTrigger() throws Exception {
        // 规则 JSON: 第一步先触发 VOLUME_ANOMALY (成交量是前一分钟 2.0 倍以上)，
        // 第二步在 5 分钟内触发 PRICE_SPIKE (分钟内价格涨幅超过 1.0%)
        String compiledRuleJson = "{\n" +
                "  \"ruleName\": \"异动放量后突发拉升\",\n" +
                "  \"symbol\": \"BTCUSDT\",\n" +
                "  \"windowSizeMinutes\": 5,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"prev\",\n" +
                "      \"conditionType\": \"VOLUME_ANOMALY\",\n" +
                "      \"operator\": \"GREATER_THAN_OR_EQUAL\",\n" +
                "      \"value\": \"2.0\"\n" +
                "    },\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"PRICE_SPIKE\",\n" +
                "      \"operator\": \"GREATER_THAN_OR_EQUAL\",\n" +
                "      \"value\": \"1.0\"\n" +
                "    }\n" +
                "  ]\n" +
                "}";

        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 21, 12, 0, 0);

        List<Object> mockKlines = new ArrayList<>();
        // 1. 基准 K 线: volume=10.0, close=60000
        mockKlines.add(createMockKline("BTCUSDT", baseTime, 60000, 60050, 59950, 60000, 10.0));
        // 2. 异常放量: volume=25.0 (比前一分钟放大 2.5倍, 触发步骤一), close=60100
        mockKlines.add(createMockKline("BTCUSDT", baseTime.plusMinutes(1), 60000, 60150, 59980, 60100, 25.0));
        // 3. 稳健过渡: volume=15.0, close=60150
        mockKlines.add(createMockKline("BTCUSDT", baseTime.plusMinutes(2), 60100, 60200, 60080, 60150, 15.0));
        // 4. 价格拉升: open=60150, close=60800 (单分钟涨幅 (60800-60150)/60150 = 1.08%, 满足步骤二 且在5分钟滑窗内，触发整个序列)
        mockKlines.add(createMockKline("BTCUSDT", baseTime.plusMinutes(3), 60150, 60900, 60100, 60800, 18.0));

        when(clickHouseJdbcTemplate.query(anyString(), anyRowMapper(), any(), any(), any()))
                .thenReturn(mockKlines);

        CepRuleDryRunService.CepDryRunResult result = dryRunService.dryRun(compiledRuleJson);

        assertNotNull(result);
        assertEquals(1, result.getTotalTriggers(), "时序状态机演进成功，应该触发 1 次序列事件");
        assertTrue(result.getMatchedTimes().get(0).contains("12:03:00"), "复杂事件触发时间应属于步骤二 K 线的 OpenTime");
    }

    @Test
    @DisplayName("dryRun — 漏报/频繁告警健康诊断检查 (0次触发或超频触发提示)")
    void testDiagnosticsDiagnostics() throws Exception {
        String compiledRuleJson = "{\n" +
                "  \"ruleName\": \"超低频异动\",\n" +
                "  \"symbol\": \"BTCUSDT\",\n" +
                "  \"windowSizeMinutes\": 10,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"PRICE_ABOVE\",\n" +
                "      \"operator\": \"GREATER_THAN\",\n" +
                "      \"value\": \"999999\"\n" +
                "    }\n" +
                "  ]\n" +
                "}";

        // 返回空列表，模拟 0 次触发
        when(clickHouseJdbcTemplate.query(anyString(), anyRowMapper(), any(), any(), any()))
                .thenReturn(new ArrayList<>());

        CepRuleDryRunService.CepDryRunResult result = dryRunService.dryRun(compiledRuleJson);

        assertNotNull(result);
        assertEquals(0, result.getTotalTriggers());
        assertEquals("INSUFFICIENT_DATA", result.getStatus());
        assertTrue(result.getDiagnostics().contains("无法判断"));
    }

    @Test
    void dryRunMustRejectUnsupportedThirdStepInsteadOfSilentlyIgnoringIt() {
        String step = "{\"conditionType\":\"PRICE_ABOVE\",\"operator\":\"GREATER_THAN\",\"value\":1}";
        String rule = "{\"symbol\":\"BTCUSDT\",\"windowSizeMinutes\":10,\"steps\":[" +
                step + "," + step + "," + step + "]}";

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> dryRunService.dryRun(rule));

        assertTrue(error.getMessage().contains("one or two steps"));
    }

    @Test
    @DisplayName("dryRun — PRICE_DROP 使用正跌幅并在超过阈值时触发")
    void priceDropShouldTriggerWhenPositiveDropExceedsThreshold() throws Exception {
        String rule = "{\"ruleName\":\"跌幅告警\",\"symbol\":\"BTCUSDT\"," +
                "\"windowSizeMinutes\":10,\"steps\":[{" +
                "\"patternName\":\"current\",\"conditionType\":\"PRICE_DROP\"," +
                "\"operator\":\"GREATER_THAN\",\"value\":\"2\"}]}";
        LocalDateTime time = LocalDateTime.of(2026, 5, 21, 13, 0);
        List<Object> klines = List.of(
                createMockKline("BTCUSDT", time, 100, 101, 96, 97, 10));
        when(clickHouseJdbcTemplate.query(anyString(), anyRowMapper(), any(), any(), any()))
                .thenReturn(klines);

        CepRuleDryRunService.CepDryRunResult result = dryRunService.dryRun(rule);

        assertEquals(1, result.getTotalTriggers());
        assertEquals("2026-05-21 13:00:00", result.getMatchedTimes().get(0));
    }
}
