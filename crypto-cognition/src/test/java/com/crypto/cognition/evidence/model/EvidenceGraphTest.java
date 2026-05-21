package com.crypto.cognition.evidence.model;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * EvidenceGraph 单元测试。
 */
@DisplayName("EvidenceGraph — 证据图容器")
class EvidenceGraphTest {

    private EvidenceGraph graph;

    @BeforeEach
    void setUp() {
        graph = new EvidenceGraph("g-001", "alert-123", "price_spike", "BTC");
    }

    @Test
    @DisplayName("addNode — 正常添加节点")
    void testAddNode() {
        EvidenceNode node = EvidenceNode.builder()
                .nodeId("n-1")
                .nodeType(NodeType.KLINE_SNAPSHOT)
                .payload("{\"open\": 65000}")
                .relevanceScore(0.9f)
                .build();

        graph.addNode(node);

        assertEquals(1, graph.nodeCount());
        assertEquals("g-001", node.getGraphId()); // graphId 自动设置
    }

    @Test
    @DisplayName("addNode — 重复 nodeId 不重复添加")
    void testAddDuplicateNode() {
        EvidenceNode n1 = EvidenceNode.builder().nodeId("n-1").nodeType(NodeType.KLINE_SNAPSHOT)
                .payload("{}").relevanceScore(0.9f).build();
        EvidenceNode n2 = EvidenceNode.builder().nodeId("n-1").nodeType(NodeType.KLINE_SNAPSHOT)
                .payload("{\"dup\": true}").relevanceScore(0.5f).build();

        graph.addNode(n1);
        graph.addNode(n2);

        assertEquals(1, graph.nodeCount());
    }

    @Test
    @DisplayName("addNode — null 安全")
    void testAddNullNode() {
        graph.addNode(null);
        assertEquals(0, graph.nodeCount());
    }

    @Test
    @DisplayName("addEdge — 正常添加边")
    void testAddEdge() {
        EvidenceEdge edge = EvidenceEdge.builder()
                .srcNodeId("n-1").dstNodeId("n-2")
                .edgeType(EdgeType.TRIGGERED_BY).weight(0.85f)
                .build();

        graph.addEdge(edge);

        assertEquals(1, graph.edgeCount());
        assertEquals("g-001", edge.getGraphId());
    }

    @Test
    @DisplayName("allNodeIds — 返回正确的 ID 集合")
    void testAllNodeIds() {
        graph.addNode(EvidenceNode.builder().nodeId("a").nodeType(NodeType.FEATURE).payload("{}").relevanceScore(0.5f).build());
        graph.addNode(EvidenceNode.builder().nodeId("b").nodeType(NodeType.TRADE_BURST).payload("{}").relevanceScore(0.3f).build());
        graph.addNode(EvidenceNode.builder().nodeId("c").nodeType(NodeType.MARKET_EVENT).payload("{}").relevanceScore(0.9f).build());

        Set<String> ids = graph.allNodeIds();

        assertEquals(Set.of("a", "b", "c"), ids);
    }

    @Test
    @DisplayName("nodesByType — 按类型过滤正确")
    void testNodesByType() {
        graph.addNode(EvidenceNode.builder().nodeId("n-1").nodeType(NodeType.KLINE_SNAPSHOT).payload("{}").relevanceScore(0.9f).build());
        graph.addNode(EvidenceNode.builder().nodeId("n-2").nodeType(NodeType.FEATURE).payload("{}").relevanceScore(0.7f).build());
        graph.addNode(EvidenceNode.builder().nodeId("n-3").nodeType(NodeType.KLINE_SNAPSHOT).payload("{}").relevanceScore(0.6f).build());

        List<EvidenceNode> klines = graph.nodesByType(NodeType.KLINE_SNAPSHOT);
        List<EvidenceNode> features = graph.nodesByType(NodeType.FEATURE);
        List<EvidenceNode> empty = graph.nodesByType(NodeType.ON_CHAIN_EVENT);

        assertEquals(2, klines.size());
        assertEquals(1, features.size());
        assertEquals(0, empty.size());
    }

    @Test
    @DisplayName("getTopKByRelevance — 按相关度降序取 Top-K")
    void testTopKByRelevance() {
        graph.addNode(EvidenceNode.builder().nodeId("low").nodeType(NodeType.FEATURE).payload("{}").relevanceScore(0.2f).build());
        graph.addNode(EvidenceNode.builder().nodeId("high").nodeType(NodeType.MARKET_EVENT).payload("{}").relevanceScore(0.95f).build());
        graph.addNode(EvidenceNode.builder().nodeId("mid").nodeType(NodeType.TRADE_BURST).payload("{}").relevanceScore(0.6f).build());

        List<EvidenceNode> top2 = graph.getTopKByRelevance(2);

        assertEquals(2, top2.size());
        assertEquals("high", top2.get(0).getNodeId());
        assertEquals("mid", top2.get(1).getNodeId());
    }

    @Test
    @DisplayName("getTopKByRelevance — k 大于节点数时返回全部")
    void testTopKExceedsSize() {
        graph.addNode(EvidenceNode.builder().nodeId("only").nodeType(NodeType.FEATURE).payload("{}").relevanceScore(0.8f).build());

        List<EvidenceNode> result = graph.getTopKByRelevance(10);

        assertEquals(1, result.size());
    }

    @Test
    @DisplayName("图属性正确初始化")
    void testGraphProperties() {
        assertEquals("g-001", graph.getGraphId());
        assertEquals("alert-123", graph.getTriggerId());
        assertEquals("price_spike", graph.getTriggerType());
        assertEquals("BTC", graph.getSymbol());
        assertNotNull(graph.getCreatedAt());
    }
}
