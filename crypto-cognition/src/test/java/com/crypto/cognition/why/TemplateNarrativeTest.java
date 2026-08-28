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
 * 验证降级响应生成器的稳健性，并确保其生成的所有回退结果 100% 能够通过 CitationLinter 的强引用校验。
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
        
        // 验证 Driver 中包含了相应的证据
        assertEquals(1, response.getDrivers().size());
        WhyResponse.Driver driver = response.getDrivers().get(0);
        assertTrue(driver.getClaim().contains("[trigger-evt-999]"));
        assertEquals(List.of("trigger-evt-999"), driver.getEvidenceIds());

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
        
        // 添加多个正向因子，包括高分和低分
        graph.addNode(EvidenceNode.builder().nodeId("kline-dump").nodeType(NodeType.KLINE_SNAPSHOT).relevanceScore(0.95f).build());
        graph.addNode(EvidenceNode.builder().nodeId("whale-dump").nodeType(NodeType.ON_CHAIN_EVENT).relevanceScore(0.85f).build());
        graph.addNode(EvidenceNode.builder().nodeId("trade-vol").nodeType(NodeType.TRADE_BURST).relevanceScore(0.75f).build());
        
        // 添加一个反向预测信号作为 CounterEvidence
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
        // 且按降序引入了前 3 个正向驱动因素 (kline-dump, whale-dump, trade-vol)
        assertTrue(response.getSummary().contains("[kline-dump]"));
        assertTrue(response.getSummary().contains("[whale-dump]"));
        assertTrue(response.getSummary().contains("[trade-vol]"));

        // 2. 验证 Drivers (最多 3 个正向因素)
        assertEquals(3, response.getDrivers().size());
        assertEquals("kline-dump", response.getDrivers().get(0).getEvidenceIds().get(0));
        assertEquals("whale-dump", response.getDrivers().get(1).getEvidenceIds().get(0));
        assertEquals("trade-vol", response.getDrivers().get(2).getEvidenceIds().get(0));
        
        // 验证置信度排序
        assertTrue(response.getDrivers().get(0).getConfidence() >= response.getDrivers().get(1).getConfidence());

        // 3. 验证 CounterEvidence (来自 MODEL_PREDICTION)
        assertEquals(1, response.getCounterEvidence().size());
        WhyResponse.CounterEvidence ce = response.getCounterEvidence().get(0);
        assertTrue(ce.getClaim().contains("[model-predict-up]"));
        assertEquals(List.of("model-predict-up"), ce.getEvidenceIds());

        // 4. 验证 Analogies (来自 CASE_HISTORY，最多 2 个)
        assertEquals(2, response.getAnalogies().size());
        assertEquals("case-2024", response.getAnalogies().get(0).getCaseId());
        assertEquals("case-2023", response.getAnalogies().get(1).getCaseId());

        // 5. 调用 Linter 强验证
        assertTrue(linter.verify(response, graph), "丰富多维降级响应也必须 100% 能够无伤通过引用校验");
    }

    @Test
    @DisplayName("fallback — 引用的合成盘口节点会被如实标注为模拟数据（去水分护栏）")
    void testSyntheticNodeDisclosedInSummary() {
        String correlationId = "why-synthetic-123";
        EvidenceGraph graph = new EvidenceGraph("g-syn", "evt-555", "MARKET_EVENT", "BTC");
        graph.addNode(EvidenceNode.builder().nodeId("trigger-evt-555").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        // 合成盘口节点（被引为驱动因子）：必须在摘要里披露其为模拟数据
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

        // Driver 仅应包含 valid-kline
        assertEquals(1, response.getDrivers().size());
        assertEquals("valid-kline", response.getDrivers().get(0).getEvidenceIds().get(0));

        // 校验通过
        assertTrue(linter.verify(response, graph));
    }
}
