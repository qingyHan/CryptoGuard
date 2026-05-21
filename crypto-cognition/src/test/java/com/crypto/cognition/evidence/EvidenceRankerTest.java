package com.crypto.cognition.evidence;

import com.crypto.cognition.evidence.model.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * EvidenceRanker 单元测试。
 */
@DisplayName("EvidenceRanker — 证据排序器")
class EvidenceRankerTest {

    private final EvidenceRanker ranker = new EvidenceRanker();

    @Test
    @DisplayName("rank — 正常 Top-K 选择并按相关度降序")
    void testRankTopK() {
        EvidenceGraph graph = new EvidenceGraph("g-1", "t-1", "alert", "ETH");
        graph.addNode(EvidenceNode.builder().nodeId("a").nodeType(NodeType.FEATURE).payload("{}").relevanceScore(0.3f).build());
        graph.addNode(EvidenceNode.builder().nodeId("b").nodeType(NodeType.MARKET_EVENT).payload("{}").relevanceScore(0.95f).build());
        graph.addNode(EvidenceNode.builder().nodeId("c").nodeType(NodeType.KLINE_SNAPSHOT).payload("{}").relevanceScore(0.7f).build());

        List<EvidenceNode> result = ranker.rank(graph, 2);

        assertEquals(2, result.size());
        assertEquals("b", result.get(0).getNodeId());
        assertEquals("c", result.get(1).getNodeId());
    }

    @Test
    @DisplayName("rank — 噪声节点（< 0.1）被过滤")
    void testNoiseFiltering() {
        EvidenceGraph graph = new EvidenceGraph("g-2", "t-2", "signal", "BTC");
        graph.addNode(EvidenceNode.builder().nodeId("good").nodeType(NodeType.FEATURE).payload("{}").relevanceScore(0.5f).build());
        graph.addNode(EvidenceNode.builder().nodeId("noise1").nodeType(NodeType.MACRO_CLOCK).payload("{}").relevanceScore(0.05f).build());
        graph.addNode(EvidenceNode.builder().nodeId("noise2").nodeType(NodeType.CASE_HISTORY).payload("{}").relevanceScore(0.08f).build());
        graph.addNode(EvidenceNode.builder().nodeId("edge").nodeType(NodeType.TRADE_BURST).payload("{}").relevanceScore(0.1f).build());

        List<EvidenceNode> result = ranker.rank(graph, 10);

        assertEquals(2, result.size()); // good + edge，两个 noise 被过滤
        assertEquals("good", result.get(0).getNodeId());
        assertEquals("edge", result.get(1).getNodeId());
    }

    @Test
    @DisplayName("rank — 空图返回空列表")
    void testEmptyGraph() {
        EvidenceGraph graph = new EvidenceGraph("g-3", "t-3", "alert", "SOL");
        List<EvidenceNode> result = ranker.rank(graph, 5);
        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("rank — null 图返回空列表")
    void testNullGraph() {
        List<EvidenceNode> result = ranker.rank(null, 5);
        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("rank — 使用默认 K=12")
    void testDefaultK() {
        EvidenceGraph graph = new EvidenceGraph("g-4", "t-4", "alert", "BTC");
        for (int i = 0; i < 20; i++) {
            graph.addNode(EvidenceNode.builder()
                    .nodeId("n-" + i).nodeType(NodeType.FEATURE)
                    .payload("{}").relevanceScore(0.5f + i * 0.02f).build());
        }

        List<EvidenceNode> result = ranker.rank(graph);

        assertEquals(12, result.size()); // 默认 K=12
        // 验证第一个是最高分
        assertTrue(result.get(0).getRelevanceScore() >= result.get(1).getRelevanceScore());
    }
}
