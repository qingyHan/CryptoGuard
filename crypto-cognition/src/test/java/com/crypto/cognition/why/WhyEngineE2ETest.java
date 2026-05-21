package com.crypto.cognition.why;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.llm.*;
import com.crypto.cognition.llm.impl.BudgetController;
import com.crypto.cognition.llm.impl.FallbackChainGateway;
import com.crypto.cognition.llm.impl.HttpLlmClient;
import com.crypto.cognition.llm.impl.ResponseCache;
import com.crypto.cognition.logging.LlmCallLogger;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Why-Engine 端到端 (E2E) 鲁棒性与故障隔离稳定性评测测试。
 * <p>
 * 覆盖在各种物理/网络和第三方大模型异常极端场景下的系统容错闭环：
 * 1. 模拟 LLM 网关多级调用超时及网络完全异常，断言自动熔断降级；
 * 2. 模拟 LLM 发生 JSON 损坏与废话干扰（如带有前缀说明等），断言解析自愈降级；
 * 3. 模拟 LLM 产生幻觉与捏造虚假证据引用，断言 Citation Linter 强验证拦截降级；
 * 4. 模拟 ClickHouse 异步落库时抛出严重物理存储异常，断言主引擎调用路径 100% 成功返回，确保辅助监控服务发生故障时物理隔离主业务。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("WhyEngine — 端到端鲁棒性与故障隔离评测")
class WhyEngineE2ETest {

    @Mock private EvidenceGraphBuilder graphBuilder;
    @Mock private HttpLlmClient primaryClient;
    @Mock private HttpLlmClient secondaryClient;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private JdbcTemplate clickHouseJdbcTemplate;

    private EvidenceRanker ranker;
    private ResponseCache responseCache;
    private BudgetController budgetController;
    private LlmCallLogger callLogger;
    private FallbackChainGateway llmGateway;
    private CitationLinter citationLinter;
    private TemplateNarrative templateNarrative;
    private ObjectMapper objectMapper;
    private WhyEngineService whyEngineService;

    private MarketEvent triggerEvent;
    private EvidenceGraph testGraph;

    @BeforeEach
    void setUp() {
        ranker = new EvidenceRanker();
        citationLinter = new CitationLinter();
        templateNarrative = new TemplateNarrative();
        objectMapper = new ObjectMapper();

        // 构造真正的依赖组件，模拟环境
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        
        CognitionProperties properties = new CognitionProperties();
        properties.getLlm().getBudget().setSlackWebhookUrl("https://hooks.slack.com/services/test/webhook");

        budgetController = new BudgetController(redisTemplate, properties);
        budgetController.configure(5_000_000L, 150_000_000L, 80);

        responseCache = new ResponseCache(redisTemplate);
        callLogger = new LlmCallLogger(clickHouseJdbcTemplate);

        llmGateway = new FallbackChainGateway(
                primaryClient,
                secondaryClient,
                budgetController,
                responseCache,
                callLogger
        );

        whyEngineService = new WhyEngineService(
                graphBuilder,
                ranker,
                llmGateway,
                citationLinter,
                templateNarrative,
                objectMapper
        );

        // 初始化基础事件与图谱
        triggerEvent = MarketEvent.builder()
                .eventId("evt-999")
                .eventType("PRICE_SPIKE")
                .symbol("BTC")
                .triggerTime(java.time.LocalDateTime.now())
                .message("BTC price spiked 5%")
                .payloadJson("{}")
                .build();

        testGraph = new EvidenceGraph("g-999", "evt-999", "MARKET_EVENT", "BTC");
        testGraph.addNode(EvidenceNode.builder().nodeId("trigger-evt-999").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).payload("{}").build());
        testGraph.addNode(EvidenceNode.builder().nodeId("trade-burst").nodeType(NodeType.TRADE_BURST).relevanceScore(0.95f).payload("{}").build());
    }

    @Test
    @DisplayName("E2E 场景 1 — 模拟 LLM 完全挂起/网络超时故障下 100% 熔断降级返回")
    void testNetworkTimeoutLlmGatewayFallback() {
        when(graphBuilder.buildFor(any(MarketEvent.class))).thenReturn(testGraph);
        
        // 模拟 primary 和 secondary 双模型均因为网络连接挂起或抛出异常
        when(primaryClient.call(any(LlmRequest.class))).thenThrow(new HttpLlmClient.LlmCallException("Primary timeout", null));
        when(secondaryClient.call(any(LlmRequest.class))).thenThrow(new HttpLlmClient.LlmCallException("Secondary connection reset", null));

        WhyResponse result = whyEngineService.analyze(triggerEvent);

        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
        // 能够回显关键驱动节点
        assertNotNull(result.getDrivers());
        assertFalse(result.getDrivers().isEmpty());
    }

    @Test
    @DisplayName("E2E 场景 2 — 模拟 LLM 产生废话文本及 JSON 结构损坏下能够优雅解析并容错降级")
    void testJsonCorruptionRobustness() {
        when(graphBuilder.buildFor(any(MarketEvent.class))).thenReturn(testGraph);

        // 模拟 LLM 返回废话干扰数据，非纯 JSON 文本
        String badResponseContent = "Sure, here is the JSON representation for the crypto causal explanation:\n" +
                "```json\n" +
                "{ \"summary\": \"BTC spiked due to massive buy orders\", \"drivers\": [{ \"claim\": \"huge trades\" }] \n" +
                "Wait, this is an incomplete JSON text... ";

        LlmResponse corruptedLlmResponse = LlmResponse.builder()
                .content(badResponseContent)
                .model("claude-3-5-sonnet")
                .correlationId("why-evt-999")
                .build();

        when(primaryClient.call(any(LlmRequest.class))).thenReturn(corruptedLlmResponse);

        WhyResponse result = whyEngineService.analyze(triggerEvent);

        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
    }

    @Test
    @DisplayName("E2E 场景 3 — 模拟 LLM 虚假引用和幻觉因子，触发 Citation Linter 强验证拦截")
    void testHallucinationCitationVerificationFailed() throws Exception {
        when(graphBuilder.buildFor(any(MarketEvent.class))).thenReturn(testGraph);

        // 模拟 LLM 返回的 JSON 中，捏造了当前证据图谱中根本不存在的虚拟节点 [fake-ghost-node] 引用
        WhyResponse mockLlmResponseContent = WhyResponse.builder()
                .summary("市场发生异动 [trigger-evt-999]。成交脉冲爆发 [trade-burst]。另外这里是一个凭空捏造的证据引用 [fake-ghost-node]！")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("发生了虚假事实 [fake-ghost-node]。")
                                .evidenceIds(List.of("fake-ghost-node"))
                                .build()
                ))
                .build();

        LlmResponse mockLlmResponse = LlmResponse.builder()
                .content(objectMapper.writeValueAsString(mockLlmResponseContent))
                .model("claude-3-5-sonnet")
                .correlationId("why-evt-999")
                .build();

        when(primaryClient.call(any(LlmRequest.class))).thenReturn(mockLlmResponse);

        WhyResponse result = whyEngineService.analyze(triggerEvent);

        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
        assertFalse(result.getSummary().contains("[fake-ghost-node]"));
    }

    @Test
    @DisplayName("E2E 场景 4 — 模拟 ClickHouse 异步审计落库故障挂起时，主业务链路完美物理隔离 100% 成功返回")
    void testClickHouseDatabaseExceptionIsolation() throws Exception {
        when(graphBuilder.buildFor(any(MarketEvent.class))).thenReturn(testGraph);

        // Mock ClickHouse 在 update 时抛出严重的底层数据连接与存储异常
        when(clickHouseJdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.RecoverableDataAccessException("ClickHouse cluster socket timeout. Connection lost."));

        // Mock LLM 成功返回
        WhyResponse mockLlmResponseContent = WhyResponse.builder()
                .summary("异动分析 [trigger-evt-999]：买盘在脉冲放大 [trade-burst]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("爆量成交 [trade-burst]。")
                                .evidenceIds(List.of("trade-burst"))
                                .build()
                ))
                .build();

        LlmResponse mockLlmResponse = LlmResponse.builder()
                .content(objectMapper.writeValueAsString(mockLlmResponseContent))
                .model("claude-3-5-sonnet")
                .correlationId("why-evt-999")
                .build();

        when(primaryClient.call(any(LlmRequest.class))).thenReturn(mockLlmResponse);

        // 执行调用（落库为异步 CompletableFuture，应该在后台被 try-catch 默默消化吞掉）
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // 主流程必须完全不受后台落库故障的影响，完美绿旗返回
        assertNotNull(result);
        assertEquals("claude-3-5-sonnet", result.getModel());
        assertTrue(result.getSummary().contains("[trade-burst]"));

        // 给 CompletableFuture 一点执行完成的时间，以确保覆盖后台运行逻辑
        TimeUnit.MILLISECONDS.sleep(100);
        
        // 验证 ClickHouse 被调用且安全地容错了，主业务 100% 畅通
        verify(clickHouseJdbcTemplate, times(1)).update(anyString(), any(), any(), any(), any(), any(), any(), any(), any());
    }
}
