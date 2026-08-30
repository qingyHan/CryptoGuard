package com.crypto.cognition.cep;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CepRuleCompiler 单元测试。
 * 验证自然语言向 Flink CEP 规则 JSON IR 的智能翻译与 24 小时 (1440分钟) 滑动窗口安全阻断门。
 *
 */
@DisplayName("CepRuleCompiler — CEP 规则编译器")
class CepRuleCompilerTest {

    private ObjectMapper objectMapper;
    private CognitionSidecarGateway sidecarGateway;
    private CognitionSidecarOutcomeRecorder outcomeRecorder;
    private CepRuleCompiler compiler;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        sidecarGateway = mock(CognitionSidecarGateway.class);
        outcomeRecorder = mock(CognitionSidecarOutcomeRecorder.class);
        compiler = new CepRuleCompiler(objectMapper, sidecarGateway, outcomeRecorder);
    }

    @Test
    @DisplayName("compile — 正常编译流程 (滑动窗口合规，P95通过)")
    void testCompileNormal() {
        String result = compiler.compile("当 ETH 5分钟内成交量暴涨 3 倍以上时通知我", "ETHUSDT");

        assertNotNull(result, "编译结果不应为 null");
        assertTrue(result.contains("本地正则规则引擎编译: "));
        assertTrue(result.contains("ETHUSDT"));
        assertTrue(result.contains("\"windowSizeMinutes\":5"));
    }

    @Test
    @DisplayName("compile — 滑窗安全护栏拦截 (超过 24 小时, 抛出异常)")
    void testCompileWindowExceeded() {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> {
            compiler.compile("当 BTC 25小时内价格上涨 5% 以上时通知我", "BTCUSDT");
        }, "超过 24 小时的滑动窗口必须被强行拦截并抛出 IllegalArgumentException");

        assertTrue(exception.getMessage().contains("最大不得超过 24 小时"), "异常提示应包含防状态爆炸的强阻断信息");
    }

    @Test
    @DisplayName("compile — Python 引擎启用但离线，触发本地正则降级自愈")
    void testCompilePythonEnabledOfflineFallback() {
        when(sidecarGateway.isEnabled()).thenReturn(true);
        when(sidecarGateway.post(
                eq("/api/cognition/cep/compile"),
                any(),
                eq(CepRuleCompiler.CepCompileResponseDto.class)))
                .thenThrow(new RuntimeException("Sidecar unavailable"));
        String result = compiler.compile("BTC 突破 70000", "BTCUSDT");

        assertNotNull(result);
        assertTrue(result.contains("本地正则规则引擎编译: "));
        assertTrue(result.contains("BTCUSDT"));
        assertTrue(result.contains("\"windowSizeMinutes\":10"));
    }

    @Test
    @DisplayName("compile — 跌幅使用正百分比并按大于阈值触发")
    void priceDropShouldUseGreaterThanOperator() throws Exception {
        String result = compiler.compile("当 BTC 下跌 2% 时通知我", "BTCUSDT");

        var root = objectMapper.readTree(result);
        var step = root.path("steps").get(0);
        assertEquals("PRICE_DROP", step.path("conditionType").asText());
        assertEquals("GREATER_THAN", step.path("operator").asText());
        assertEquals("2", step.path("value").asText());
    }

    @Test
    @DisplayName("compile — 超出 dry-run 能力的三步规则必须显式拒绝")
    void compileShouldRejectUnsupportedThirdStep() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                compiler.compile("BTC 突破 60000 且成交量 2 倍且价格上涨 1%", "BTCUSDT"));

        assertTrue(error.getMessage().contains("一到两个"));
    }

    @Test
    @DisplayName("compile — 无法识别的规则不得伪造固定价格尖峰条件")
    void compileShouldRejectUnrecognizedRuleWithoutInventingCondition() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> compiler.compile("当链上大额转账发生时通知我", "BTCUSDT"));

        assertTrue(error.getMessage().contains("无 LLM 确定性编译范围"));
    }

    @Test
    @DisplayName("compile — 控制面与 Flink 运行时共享完整 IR 护栏")
    void compileShouldRejectRuntimeIncompatibleSidecarRule() {
        when(sidecarGateway.isEnabled()).thenReturn(true);
        when(sidecarGateway.post(
                eq("/api/cognition/cep/compile"),
                any(),
                eq(CepRuleCompiler.CepCompileResponseDto.class)))
                .thenReturn(new CepRuleCompiler.CepCompileResponseDto("""
                        {"ruleName":"bad","symbol":"BTCUSDT","windowSizeMinutes":5,
                         "steps":[{"patternName":"../unsafe","conditionType":"PRICE_ABOVE",
                         "operator":"GREATER_THAN","value":"1e100000"}]}
                        """));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> compiler.compile("BTC 高于阈值", "BTCUSDT"));

        assertTrue(error.getMessage().contains("patternName") || error.getMessage().contains("1e18"));
    }
}
