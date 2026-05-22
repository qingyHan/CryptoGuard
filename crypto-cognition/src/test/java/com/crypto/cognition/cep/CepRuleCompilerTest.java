package com.crypto.cognition.cep;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * CepRuleCompiler 单元测试。
 * 验证自然语言向 Flink CEP 规则 JSON IR 的智能翻译与 24 小时 (1440分钟) 滑动窗口安全阻断门。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@DisplayName("CepRuleCompiler — CEP 规则编译器")
class CepRuleCompilerTest {

    private LlmGateway llmGateway;
    private ObjectMapper objectMapper;
    private CepRuleCompiler compiler;

    @BeforeEach
    void setUp() {
        llmGateway = Mockito.mock(LlmGateway.class);
        objectMapper = new ObjectMapper();
        compiler = new CepRuleCompiler(llmGateway, objectMapper);
    }

    @Test
    @DisplayName("compile — 正常编译流程 (滑动窗口合规，P95通过)")
    void testCompileNormal() {
        String mockResponseContent = "{\n" +
                "  \"ruleName\": \"ETH 5分钟放量暴涨\",\n" +
                "  \"symbol\": \"ETHUSDT\",\n" +
                "  \"windowSizeMinutes\": 5,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"VOLUME_ANOMALY\",\n" +
                "      \"operator\": \"GREATER_THAN_OR_EQUAL\",\n" +
                "      \"value\": \"3.0\"\n" +
                "    }\n" +
                "  ]\n" +
                "}";

        LlmResponse mockResponse = new LlmResponse();
        mockResponse.setContent(mockResponseContent);
        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(mockResponse);

        String result = compiler.compile("当 ETH 5分钟内成交量暴涨 3 倍以上时通知我", "ETHUSDT");

        assertNotNull(result, "编译结果不应为 null");
        assertTrue(result.contains("ETH 5分钟放量暴涨"));
        assertTrue(result.contains("ETHUSDT"));
        assertTrue(result.contains("\"windowSizeMinutes\": 5"));
    }

    @Test
    @DisplayName("compile — 滑窗安全护栏拦截 (超过 24 小时, 抛出异常)")
    void testCompileWindowExceeded() {
        // 模拟 LLM 产生了一个滑动窗口为 1500 分钟 (25小时) 的规则
        String mockResponseContent = "{\n" +
                "  \"ruleName\": \"BTC 25小时异常检测\",\n" +
                "  \"symbol\": \"BTCUSDT\",\n" +
                "  \"windowSizeMinutes\": 1500,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"PRICE_SPIKE\",\n" +
                "      \"operator\": \"GREATER_THAN\",\n" +
                "      \"value\": \"5.0\"\n" +
                "    }\n" +
                "  ]\n" +
                "}";

        LlmResponse mockResponse = new LlmResponse();
        mockResponse.setContent(mockResponseContent);
        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(mockResponse);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> {
            compiler.compile("当 BTC 25小时内价格上涨 5% 以上时通知我", "BTCUSDT");
        }, "超过 24 小时的滑动窗口必须被强行拦截并抛出 IllegalArgumentException");

        assertTrue(exception.getMessage().contains("最大不得超过 24 小时"), "异常提示应包含防状态爆炸的强阻断信息");
    }

    @Test
    @DisplayName("compile — 清理 Markdown 标记后的 JSON")
    void testCompileCleanMarkdown() {
        String mockResponseContent = "```json\n" +
                "{\n" +
                "  \"ruleName\": \"BTC突破7万\",\n" +
                "  \"symbol\": \"BTCUSDT\",\n" +
                "  \"windowSizeMinutes\": 10,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"PRICE_ABOVE\",\n" +
                "      \"operator\": \"GREATER_THAN\",\n" +
                "      \"value\": \"70000\"\n" +
                "    }\n" +
                "  ]\n" +
                "}\n" +
                "```";

        LlmResponse mockResponse = new LlmResponse();
        mockResponse.setContent(mockResponseContent);
        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(mockResponse);

        String result = compiler.compile("BTC 突破 70000", "BTCUSDT");

        assertNotNull(result);
        assertFalse(result.startsWith("```"), "清理辅助方法应当完全擦除 markdown 代码块标记");
    }
}
