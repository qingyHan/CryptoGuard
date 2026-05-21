package com.crypto.cognition.why;

import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * WhyEngineService 单元测试。
 * 覆盖完整的 6 阶段防御性因果叙事生命周期：
 * 1. Happy Path 正常全流程
 * 2. 大模型调用整体失败/网络超时优雅降级
 * 3. 大模型输出非 JSON 格式/JSON 损坏容错降级
 * 4. 大模型返回虽然是 JSON 但引用规则被 CitationLinter 拦截降级
 * 5. 全流程中突发未知严重异常 (RuntimeException) 的底层安全网兜底降级
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("WhyEngineService — 因果分析核心引擎")
class WhyEngineServiceTest {

    @Mock
    private EvidenceGraphBuilder graphBuilder;

    private EvidenceRanker ranker;
    
    @Mock
    private LlmGateway llmGateway;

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

        // 构造核心服务实例，加载 resources/prompts/why_narrative.tmpl
        whyEngineService = new WhyEngineService(
                graphBuilder,
                ranker,
                llmGateway,
                citationLinter,
                templateNarrative,
                objectMapper
        );

        // 初始化通用测试变量
        triggerEvent = MarketEvent.builder()
                .eventId("evt-12345")
                .eventType("ALERT")
                .symbol("ETH")
                .triggerTime(java.time.LocalDateTime.now())
                .message("ETH price drop")
                .payloadJson("{}")
                .build();

        testGraph = new EvidenceGraph("g-12345", "evt-12345", "MARKET_EVENT", "ETH");
        testGraph.addNode(EvidenceNode.builder().nodeId("trigger-evt-12345").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        testGraph.addNode(EvidenceNode.builder().nodeId("whale-move").nodeType(NodeType.ON_CHAIN_EVENT).relevanceScore(0.85f).build());
        testGraph.addNode(EvidenceNode.builder().nodeId("trade-burst").nodeType(NodeType.TRADE_BURST).relevanceScore(0.9f).build());
        testGraph.addNode(EvidenceNode.builder().nodeId("model-predict").nodeType(NodeType.MODEL_PREDICTION).relevanceScore(0.7f).build());
        testGraph.addNode(EvidenceNode.builder().nodeId("case-history").nodeType(NodeType.CASE_HISTORY).relevanceScore(0.6f).build());
    }

    @Test
    @DisplayName("analyze — Happy Path (完美解析与引用对齐，流程无懈可击)")
    void testHappyPath() throws Exception {
        // Mock 阶段 1 BUILD: 返回完整证据图谱
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        // Mock 阶段 4 GENERATE: 返回完全合规的大模型标准 JSON
        WhyResponse mockLlmResponseContent = WhyResponse.builder()
                .summary("市场突发异动事件 [trigger-evt-12345]。巨鲸抛售行为被链上监测捕获 [whale-move]。成交量同时出现脉冲式放大 [trade-burst]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸地址大规模出货 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.9)
                                .build()
                ))
                .counterEvidence(List.of(
                        WhyResponse.CounterEvidence.builder()
                                .claim("量化预测模型偏多 [model-predict]。")
                                .evidenceIds(List.of("model-predict"))
                                .build()
                ))
                .analogies(List.of(
                        WhyResponse.Analogy.builder()
                                .caseId("case-history")
                                .similarity(0.6)
                                .build()
                ))
                .build();

        String jsonString = objectMapper.writeValueAsString(mockLlmResponseContent);

        LlmResponse mockLlmResponse = LlmResponse.builder()
                .content(jsonString)
                .model("claude-3-5-sonnet")
                .tokensIn(1200)
                .tokensOut(800)
                .latencyMs(1200)
                .correlationId("why-evt-12345")
                .fallbackUsed(false)
                .build();

        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(mockLlmResponse);

        // 执行调用
        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // 断言验证
        assertNotNull(result);
        assertEquals("claude-3-5-sonnet", result.getModel());
        assertEquals("why-evt-12345", result.getCorrelationId());
        assertEquals(1200, result.getTokensIn());
        assertEquals(800, result.getTokensOut());
        assertTrue(result.getSummary().contains("[whale-move]"));
        assertEquals(1, result.getDrivers().size());
        assertEquals("whale-move", result.getDrivers().get(0).getEvidenceIds().get(0));

        // 验证请求参数
        ArgumentCaptor<LlmRequest> requestCaptor = ArgumentCaptor.forClass(LlmRequest.class);
        verify(llmGateway).complete(requestCaptor.capture());
        LlmRequest capturedRequest = requestCaptor.getValue();
        assertEquals(3000, capturedRequest.getBudgetTokens());
        assertEquals(0.2, capturedRequest.getTemperature());
        assertNotNull(capturedRequest.getCacheKey());
    }

    @Test
    @DisplayName("analyze — 大模型网关调用失败（或返回网关级降级），优雅降级为本地规则模板叙事")
    void testLlmGatewayFailureFallback() {
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        // 情况一：抛出异常
        when(llmGateway.complete(any(LlmRequest.class))).thenThrow(new RuntimeException("LLM Gateway Connection Timeout"));

        WhyResponse result1 = whyEngineService.analyze(triggerEvent);
        assertNotNull(result1);
        assertEquals("local_template_fallback", result1.getModel());
        assertTrue(result1.getSummary().contains("[本地规则摘要]"));
        assertTrue(result1.getSummary().contains("[trade-burst]") || result1.getSummary().contains("[whale-move]"));

        // 情况二：网关返回 fallbackUsed = true 的 local_template_fallback 响应
        LlmResponse fallbackLlmResponse = LlmResponse.builder()
                .content("")
                .model("local_template_fallback")
                .fallbackUsed(true)
                .correlationId("why-evt-12345")
                .build();

        reset(llmGateway);
        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(fallbackLlmResponse);

        WhyResponse result2 = whyEngineService.analyze(triggerEvent);
        assertNotNull(result2);
        assertEquals("local_template_fallback", result2.getModel());
    }

    @Test
    @DisplayName("analyze — 大模型输出 JSON 结构损坏，被解析器拦截，优雅降级为本地规则模板叙事")
    void testJsonCorruptionFallback() {
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        // 返回损坏的 JSON 或说明文本
        LlmResponse badJsonResponse = LlmResponse.builder()
                .content("Here is your analysis in JSON but with conversational text prefix... { \"summary\": \"oops\" ")
                .model("gpt-4o")
                .fallbackUsed(false)
                .correlationId("why-evt-12345")
                .build();

        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(badJsonResponse);

        WhyResponse result = whyEngineService.analyze(triggerEvent);
        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
    }

    @Test
    @DisplayName("analyze — 大模型返回的 JSON 合法但引用规则被 CitationLinter 拦截（虚构引用），优雅降级为本地规则模板叙事")
    void testLinterVerificationFailureFallback() throws Exception {
        when(graphBuilder.buildFor(triggerEvent)).thenReturn(testGraph);

        // 构造一个包含虚假引用 [fake-ghost-node] 的响应
        WhyResponse badLlmResponseContent = WhyResponse.builder()
                .summary("市场突发异动事件 [trigger-evt-12345]。巨鲸抛售行为被链上监测捕获 [whale-move]。这是一句带有虚假引用的句子 [fake-ghost-node]！")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸地址大规模出货 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.9)
                                .build()
                ))
                .build();

        String jsonString = objectMapper.writeValueAsString(badLlmResponseContent);

        LlmResponse mockLlmResponse = LlmResponse.builder()
                .content(jsonString)
                .model("claude-3-5-sonnet")
                .tokensIn(1200)
                .tokensOut(800)
                .latencyMs(1200)
                .correlationId("why-evt-12345")
                .fallbackUsed(false)
                .build();

        when(llmGateway.complete(any(LlmRequest.class))).thenReturn(mockLlmResponse);

        WhyResponse result = whyEngineService.analyze(triggerEvent);

        // 验证虽然 LLM 返回了 JSON 且解析成功，但由于 Linter 校验失败，最终仍然被强制降级为本地规则摘要
        assertNotNull(result);
        assertEquals("local_template_fallback", result.getModel());
        assertTrue(result.getSummary().contains("[本地规则摘要]"));
        assertFalse(result.getSummary().contains("[fake-ghost-node]"));
    }

    @Test
    @DisplayName("analyze — 流程任意环节抛出未知异常，底层安全网兜底优雅降级")
    void testUnexpectedEngineExceptionSafetyNet() {
        // 情况一：构建图谱时直接抛出严重异常
        when(graphBuilder.buildFor(triggerEvent)).thenThrow(new NullPointerException("Graph DB Down"));

        WhyResponse result1 = whyEngineService.analyze(triggerEvent);
        assertNotNull(result1);
        // 应该返回极度简陋的安全备用响应（graph 传入 null）
        assertEquals("local_template_fallback", result1.getModel());
        assertTrue(result1.getSummary().contains("证据数据源异常，无法构建分析摘要。"));
        assertTrue(result1.getDrivers().isEmpty());
    }
}
