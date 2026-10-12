package com.crypto.cognition.why;

import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.why.model.WhyResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TemplateNarrative 本地回退模板降级测试。
 * 验证模板不产生无依据的主张；有证据时保持引用有效，空证据不制造占位引用。
 */
@DisplayName("TemplateNarrative — 本地回退模板生成器")
class TemplateNarrativeTest {

    private TemplateNarrative narrative;
    private CitationLinter linter;

    @BeforeEach
    void setUp() {
        narrative = new TemplateNarrative();
        linter = new CitationLinter();
    }

    @Test
    @DisplayName("fallback — Graph 为 null 时的极限容错降级")
    void testFallbackWithNullGraph() {
        String correlationId = "err-correlation-123";
        WhyResponse response = narrative.fallback(null, correlationId, "Test null graph exception");

        assertNotNull(response);
        assertEquals("local_template_fallback", response.getModel());
        assertEquals("DETERMINISTIC_FALLBACK", response.getExecutionPath());
        assertEquals("Test null graph exception", response.getDegradedReason());
        assertEquals(correlationId, response.getCorrelationId());
        assertTrue(response.getSummary().contains("证据数据源异常"));
        assertTrue(response.getDrivers().isEmpty());
        assertTrue(response.getCounterEvidence().isEmpty());
        assertTrue(response.getAnalogies().isEmpty());
    }

    @Test
    @DisplayName("fallback — 图谱中仅有触发器节点时的降级（且生成的 Response 必须通过 Linter 校验）")
    void testFallbackWithTriggerOnly() {
        String correlationId = "why-trigger-only-123";
        EvidenceGraph graph = new EvidenceGraph("g-trigger-only", "evt-999", "TRADE_BURST", "BTC");
        // 按照 TemplateNarrative 中的逻辑，trigger 节点的 ID 会被映射为 trigger-evt-999
        graph.addNode(EvidenceNode.builder()
                .nodeId("trigger-evt-999")
                .nodeType(NodeType.MARKET_EVENT)
                .relevanceScore(1.0f)
                .build());

        WhyResponse response = narrative.fallback(graph, correlationId, "Test trigger only case");

        assertNotNull(response);
        assertEquals("local_template_fallback", response.getModel());
        assertEquals("DETERMINISTIC_FALLBACK", response.getExecutionPath());
        assertEquals(correlationId, response.getCorrelationId());
        
        // 验证摘要引用了 trigger-evt-999 节点
        assertTrue(response.getSummary().contains("[trigger-evt-999]"));
        
        // 触发记录存在，不足以生成原因或置信度。
        assertTrue(response.getDrivers().isEmpty());
        assertTrue(response.getSummary().contains("来源未知"));

        // 验证该降级响应可以通过 Linter 强引用校验
        assertTrue(linter.verify(response, graph), "极简降级响应也必须 100% 通过引用校验");
    }

    @Test
    @DisplayName("fallback — 完整多维丰富图谱下的降级（且生成的所有元素必须通过 Linter 校验）")
    void testFallbackWithRichGraph() {
        String correlationId = "why-rich-123";
        EvidenceGraph graph = new EvidenceGraph("g-rich", "evt-888", "MARKET_EVENT", "ETH");
        
        // 添加核心触发节点
        graph.addNode(EvidenceNode.builder().nodeId("trigger-evt-888").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        
        // 添加不同重要程度的节点，但这些分数不证明正向驱动。
        graph.addNode(EvidenceNode.builder().nodeId("kline-dump").nodeType(NodeType.KLINE_SNAPSHOT).relevanceScore(0.95f).build());
        graph.addNode(EvidenceNode.builder().nodeId("whale-dump").nodeType(NodeType.ON_CHAIN_EVENT).relevanceScore(0.85f).build());
        graph.addNode(EvidenceNode.builder().nodeId("trade-vol").nodeType(NodeType.TRADE_BURST).relevanceScore(0.75f).build());
        
        // 仅有模型节点类型不能证明信号与事件方向冲突。
        graph.addNode(EvidenceNode.builder().nodeId("model-predict-up").nodeType(NodeType.MODEL_PREDICTION).relevanceScore(0.70f).build());
        
        // 添加两个历史案例作为 Analogies
        graph.addNode(EvidenceNode.builder().nodeId("case-2024").nodeType(NodeType.CASE_HISTORY).relevanceScore(0.72f).build());
        graph.addNode(EvidenceNode.builder().nodeId("case-2023").nodeType(NodeType.CASE_HISTORY).relevanceScore(0.65f).build());

        WhyResponse response = narrative.fallback(graph, correlationId, "Simulated LLM Timeout");

        assertNotNull(response);
        assertEquals("local_template_fallback", response.getModel());
        assertEquals(correlationId, response.getCorrelationId());

        // 1. 验证 Summary
        // 应当包含触发点引用
        assertTrue(response.getSummary().contains("[trigger-evt-888]"));
        // 目录保留实际节点引用。
        assertTrue(response.getSummary().contains("[kline-dump]"));
        assertTrue(response.getSummary().contains("[whale-dump]"));
        assertTrue(response.getSummary().contains("[trade-vol]"));

        // 不把节点类型或分数解释为正向、反向、置信度或真实案例相似度。
        assertTrue(response.getDrivers().isEmpty());
        assertTrue(response.getCounterEvidence().isEmpty());
        assertTrue(response.getAnalogies().isEmpty());
        assertEquals(7, response.getNodes().size());
        assertTrue(response.getSummary().contains("[model-predict-up]"));
        assertTrue(response.getSummary().contains("[case-2024]"));
        assertFalse(response.getSummary().contains("高度共现"));
        assertFalse(response.getSummary().contains("强相关"));

        // 5. 调用 Linter 强验证
        assertTrue(linter.verify(response, graph), "丰富多维降级响应也必须 100% 能够无伤通过引用校验");
    }

    @Test
    @DisplayName("fallback — 引用的合成盘口节点会被如实标注为模拟数据（去水分护栏）")
    void testSyntheticNodeDisclosedInSummary() {
        String correlationId = "why-synthetic-123";
        EvidenceGraph graph = new EvidenceGraph("g-syn", "evt-555", "MARKET_EVENT", "BTC");
        graph.addNode(EvidenceNode.builder().nodeId("trigger-evt-555").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        // 合成盘口进入证据目录时，必须披露其为模拟数据。
        graph.addNode(EvidenceNode.builder().nodeId("orderbook-syn").nodeType(NodeType.ORDERBOOK_SNAPSHOT)
                .relevanceScore(0.7f).provenance(DataProvenance.SYNTHETIC).build());

        WhyResponse response = narrative.fallback(graph, correlationId, "synthetic disclosure test");

        assertTrue(response.getSummary().contains("[orderbook-syn]"), "应引用盘口节点");
        assertTrue(response.getSummary().contains("模拟数据"), "合成盘口必须被披露为模拟数据");
        assertTrue(response.getSummary().contains("盘口快照"), "应点名是哪类数据为合成");
        assertTrue(linter.verify(response, graph));
    }

    @Test
    @DisplayName("fallback — 全部为真实观测数据时不出现模拟数据免责")
    void testObservedNodesNoSyntheticDisclaimer() {
        String correlationId = "why-observed-123";
        EvidenceGraph graph = new EvidenceGraph("g-obs", "evt-556", "MARKET_EVENT", "ETH");
        graph.addNode(EvidenceNode.builder().nodeId("trigger-evt-556").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        graph.addNode(EvidenceNode.builder().nodeId("kline-real").nodeType(NodeType.KLINE_SNAPSHOT).relevanceScore(0.9f).build());

        WhyResponse response = narrative.fallback(graph, correlationId, "observed only test");

        assertFalse(response.getSummary().contains("模拟数据"), "真实观测数据不应出现模拟免责");
    }

    @Test
    @DisplayName("fallback — 低相关度噪声节点被排除且不影响叙事生成")
    void testNoiseNodesExcludedFromFallback() {
        String correlationId = "why-noise-123";
        EvidenceGraph graph = new EvidenceGraph("g-noise", "evt-777", "MARKET_EVENT", "SOL");
        
        graph.addNode(EvidenceNode.builder().nodeId("trigger-evt-777").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        // 有效节点
        graph.addNode(EvidenceNode.builder().nodeId("valid-kline").nodeType(NodeType.KLINE_SNAPSHOT).relevanceScore(0.5f).build());
        // 噪声节点 (score < 0.1f)
        graph.addNode(EvidenceNode.builder().nodeId("noise-chain").nodeType(NodeType.ON_CHAIN_EVENT).relevanceScore(0.05f).build());
        graph.addNode(EvidenceNode.builder().nodeId("noise-case").nodeType(NodeType.CASE_HISTORY).relevanceScore(0.09f).build());

        WhyResponse response = narrative.fallback(graph, correlationId, "Low relevance filter test");

        assertNotNull(response);
        // 摘要不应该包含任何噪声节点引用
        assertFalse(response.getSummary().contains("[noise-chain]"));
        assertFalse(response.getSummary().contains("[noise-case]"));

        assertTrue(response.getDrivers().isEmpty());
        assertEquals(2, response.getNodes().size());
        assertTrue(response.getSummary().contains("[valid-kline]"));

        // 校验通过
        assertTrue(linter.verify(response, graph));
    }

    @Test
    void emptyGraphDoesNotInventTriggerReference() {
        EvidenceGraph graph = new EvidenceGraph("empty", "missing", "ALERT", "BTC");
        WhyResponse response = narrative.fallback(graph, "test", "unavailable");
        assertFalse(response.getSummary().contains("[trigger-missing]"));
        assertTrue(response.getNodes().isEmpty());
        assertTrue(response.getDrivers().isEmpty());
    }
}
