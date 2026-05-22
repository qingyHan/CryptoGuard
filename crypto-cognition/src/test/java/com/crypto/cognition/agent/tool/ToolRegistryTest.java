package com.crypto.cognition.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ToolRegistry 核心功能与安全拦截边界单元测试。
 *
 * @author Antigravity
 */
public class ToolRegistryTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private ToolRegistry registry;
    private AgentContext context;

    @BeforeEach
    public void setUp() {
        registry = new ToolRegistry(new ArrayList<>());
        context = AgentContext.builder()
                .correlationId("test-session-123")
                .symbol("BTCUSDT")
                .baseTime(LocalDateTime.now())
                .maxSteps(8)
                .tokenBudget(5000)
                .build();
    }

    /**
     * 测试工具成功注册并发现。
     */
    @Test
    public void testRegisterAndGet() throws Exception {
        Tool mockTool = createMockTool("test_tool", "测试工具", 
                "{\"type\":\"object\",\"properties\":{\"symbol\":{\"type\":\"string\"}},\"required\":[\"symbol\"]}");
        
        registry.register(mockTool);

        assertTrue(registry.getTool("test_tool").isPresent());
        assertEquals("测试工具", registry.getTool("test_tool").get().description());
    }

    /**
     * 测试参数校验通过且执行成功。
     */
    @Test
    public void testInvokeSuccess() throws Exception {
        Tool mockTool = createMockTool("query_kline", "查询K线", 
                "{\"type\":\"object\",\"properties\":{\"symbol\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100}},\"required\":[\"symbol\"]}");
        
        registry.register(mockTool);

        JsonNode input = mapper.readTree("{\"symbol\":\"BTCUSDT\",\"limit\":50}");
        Observation observation = registry.invoke("query_kline", input, context);

        assertTrue(observation.isSuccess());
        assertNull(observation.getError());
        assertEquals("query_kline", observation.getToolName());
        assertNotNull(observation.getData());
        assertEquals("BTCUSDT", observation.getData().get("symbol").asText());
    }

    /**
     * 测试缺少必填参数拦截。
     */
    @Test
    public void testInvokeMissingRequired() throws Exception {
        Tool mockTool = createMockTool("query_kline", "查询K线", 
                "{\"type\":\"object\",\"properties\":{\"symbol\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}},\"required\":[\"symbol\"]}");
        
        registry.register(mockTool);

        // 缺少必填的 symbol
        JsonNode input = mapper.readTree("{\"limit\":50}");
        Observation observation = registry.invoke("query_kline", input, context);

        assertFalse(observation.isSuccess());
        assertNotNull(observation.getError());
        assertTrue(observation.getError().contains("缺少必填字段 [symbol]"));
    }

    /**
     * 测试参数数据类型错误拦截。
     */
    @Test
    public void testInvokeTypeMismatch() throws Exception {
        Tool mockTool = createMockTool("query_kline", "查询K线", 
                "{\"type\":\"object\",\"properties\":{\"symbol\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}},\"required\":[\"symbol\"]}");
        
        registry.register(mockTool);

        // limit 应该是整型，这里传入字符串
        JsonNode input = mapper.readTree("{\"symbol\":\"BTCUSDT\",\"limit\":\"not-a-number\"}");
        Observation observation = registry.invoke("query_kline", input, context);

        assertFalse(observation.isSuccess());
        assertNotNull(observation.getError());
        assertTrue(observation.getError().contains("类型错误"));
    }

    /**
     * 测试数值大小上限/下限拦截。
     */
    @Test
    public void testInvokeRangeViolation() throws Exception {
        Tool mockTool = createMockTool("query_kline", "查询K线", 
                "{\"type\":\"object\",\"properties\":{\"symbol\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100}},\"required\":[\"symbol\"]}");
        
        registry.register(mockTool);

        // limit 越界超过 maximum=100
        JsonNode input1 = mapper.readTree("{\"symbol\":\"BTCUSDT\",\"limit\":150}");
        Observation observation1 = registry.invoke("query_kline", input1, context);

        assertFalse(observation1.isSuccess());
        assertTrue(observation1.getError().contains("不得大于上限"));

        // limit 越界低于 minimum=1
        JsonNode input2 = mapper.readTree("{\"symbol\":\"BTCUSDT\",\"limit\":0}");
        Observation observation2 = registry.invoke("query_kline", input2, context);

        assertFalse(observation2.isSuccess());
        assertTrue(observation2.getError().contains("不得小于下限"));
    }

    /**
     * 测试未注册工具拦截。
     */
    @Test
    public void testInvokeNotFound() throws Exception {
        JsonNode input = mapper.readTree("{\"symbol\":\"BTCUSDT\"}");
        Observation observation = registry.invoke("unknown_tool", input, context);

        assertFalse(observation.isSuccess());
        assertTrue(observation.getError().contains("not found"));
    }

    /**
     * 测试运行时捕获并隔离未处理异常。
     */
    @Test
    public void testInvokeRuntimeExceptionBoundary() throws Exception {
        Tool throwingTool = new Tool() {
            @Override
            public String name() {
                return "buggy_tool";
            }

            @Override
            public String description() {
                return "抛出异常的工具";
            }

            @Override
            public JsonNode inputSchema() {
                return mapper.createObjectNode();
            }

            @Override
            public JsonNode outputSchema() {
                return mapper.createObjectNode();
            }

            @Override
            public int costEstimateTokens() {
                return 100;
            }

            @Override
            public int latencyP95Ms() {
                return 100;
            }

            @Override
            public Observation invoke(JsonNode input, AgentContext ctx) {
                throw new NullPointerException("模拟底层空指针异常");
            }
        };

        registry.register(throwingTool);

        Observation observation = registry.invoke("buggy_tool", mapper.createObjectNode(), context);

        assertFalse(observation.isSuccess());
        assertTrue(observation.getError().contains("Runtime exception"));
        assertTrue(observation.getError().contains("模拟底层空指针异常"));
    }

    private Tool createMockTool(String name, String desc, String inputSchemaJson) throws Exception {
        JsonNode schemaNode = mapper.readTree(inputSchemaJson);
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return desc;
            }

            @Override
            public JsonNode inputSchema() {
                return schemaNode;
            }

            @Override
            public JsonNode outputSchema() {
                return mapper.createObjectNode();
            }

            @Override
            public int costEstimateTokens() {
                return 10;
            }

            @Override
            public int latencyP95Ms() {
                return 50;
            }

            @Override
            public Observation invoke(JsonNode input, AgentContext ctx) {
                return Observation.builder()
                        .toolName(name)
                        .success(true)
                        .data(input)
                        .build();
            }
        };
    }
}
