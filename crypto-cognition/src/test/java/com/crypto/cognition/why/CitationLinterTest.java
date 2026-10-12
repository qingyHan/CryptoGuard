package com.crypto.cognition.why;

import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.why.model.WhyResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CitationLinter 引用校验器单元测试。
 * 覆盖严格的断句校验、虚构引用过滤、证据图谱对齐等各类正常与异常分支。
 */
@DisplayName("CitationLinter — 引用校验器")
class CitationLinterTest {

    private CitationLinter linter;
    private EvidenceGraph graph;

    @BeforeEach
    void setUp() {
        linter = new CitationLinter();
        
        // 初始化包含一些合法节点的证据图谱
        graph = new EvidenceGraph("g-test", "t-test", "MARKET_EVENT", "BTC");
        graph.addNode(EvidenceNode.builder().nodeId("trigger-test").nodeType(NodeType.MARKET_EVENT).relevanceScore(1.0f).build());
        graph.addNode(EvidenceNode.builder().nodeId("whale-move").nodeType(NodeType.ON_CHAIN_EVENT).relevanceScore(0.85f).build());
        graph.addNode(EvidenceNode.builder().nodeId("trade-burst").nodeType(NodeType.TRADE_BURST).relevanceScore(0.9f).build());
        graph.addNode(EvidenceNode.builder().nodeId("model-predict").nodeType(NodeType.MODEL_PREDICTION).relevanceScore(0.7f).build());
        graph.addNode(EvidenceNode.builder().nodeId("case-history-1").nodeType(NodeType.CASE_HISTORY).relevanceScore(0.6f).build());
    }

    @Test
    @DisplayName("verify — Happy Path (所有引用完美对齐)")
    void testHappyPath() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。巨鲸在链上大量抛售资产 [whale-move]！成交量出现断崖式暴增 [trade-burst]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("大额巨鲸转账活动引发了市场踩踏 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build(),
                        WhyResponse.Driver.builder()
                                .claim("市场成交瞬间爆表 [trade-burst]。")
                                .evidenceIds(List.of("trade-burst"))
                                .confidence(0.90)
                                .build()
                ))
                .counterEvidence(List.of(
                        WhyResponse.CounterEvidence.builder()
                                .claim("量化推理模型给出反向看多预测 [model-predict]。")
                                .evidenceIds(List.of("model-predict"))
                                .build()
                ))
                .analogies(List.of(
                        WhyResponse.Analogy.builder()
                                .caseId("case-history-1")
                                .postOutcomePct(-0.025)
                                .similarity(0.6)
                                .build()
                ))
                .build();

        assertTrue(linter.verify(response, graph), "完美契合引用规范的因果分析应通过校验");
    }

    @Test
    @DisplayName("verify — 摘要某一句缺失引用 (校验失败)")
    void testSummaryMissingCitation() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。这是一句没有任何引用的过渡句。成交量出现断崖式暴增 [trade-burst]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸转账活动 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build()
                ))
                .build();

        assertFalse(linter.verify(response, graph), "摘要中有句子缺失引用，应当校验失败");
    }

    @Test
    @DisplayName("verify — 摘要中引用不存在的虚构节点 (校验失败)")
    void testSummaryFakeCitation() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。巨鲸转账引发踩踏 [fake-whale-node]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸转账活动 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build()
                ))
                .build();

        assertFalse(linter.verify(response, graph), "摘要引用了不存在的虚假节点，应当校验失败");
    }

    @Test
    @DisplayName("verify — Driver 的 claim 缺失引用 (校验失败)")
    void testDriverClaimMissingCitation() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸在链上大量抛售资产，但这里忘了加任何中括号节点引用")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build()
                ))
                .build();

        assertFalse(linter.verify(response, graph), "Driver 的 claim 缺失引用，应当校验失败");
    }

    @Test
    @DisplayName("verify — Driver 的 claim 引用虚假节点 (校验失败)")
    void testDriverClaimFakeCitation() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸在链上大量抛售资产 [fake-node-id]！")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build()
                ))
                .build();

        assertFalse(linter.verify(response, graph), "Driver 的 claim 引用虚假节点，应当校验失败");
    }

    @Test
    @DisplayName("verify — Driver 的 evidence_ids 包含非法节点 (校验失败)")
    void testDriverEvidenceIdsFake() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸在链上大量抛售资产 [whale-move]！")
                                .evidenceIds(List.of("whale-move", "fake-node-id"))
                                .confidence(0.85)
                                .build()
                ))
                .build();

        assertFalse(linter.verify(response, graph), "Driver 的 evidence_ids 包含非法节点 ID，应当校验失败");
    }

    @Test
    @DisplayName("verify — 允许无驱动结论，仍拒绝缺失字段或空主张")
    void testDriverEmptyAndNullFields() {
        WhyResponse r1 = WhyResponse.builder()
                .summary("核心摘要句一 [trigger-test]。")
                .drivers(Collections.emptyList())
                .build();
        assertTrue(linter.verify(r1, graph), "不得强制证据不足的响应生成驱动因素");
        r1.setDrivers(null);
        assertFalse(linter.verify(r1, graph), "字段缺失仍拒绝");

        WhyResponse r2 = WhyResponse.builder()
                .summary("核心摘要句一 [trigger-test]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("  ") // 空白字符串
                                .evidenceIds(List.of("whale-move"))
                                .build()
                ))
                .build();
        assertFalse(linter.verify(r2, graph), "Driver 的 claim 为空，应校验失败");

        WhyResponse r3 = WhyResponse.builder()
                .summary("核心摘要句一 [trigger-test]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("合理 claim [whale-move]。")
                                .evidenceIds(Collections.emptyList()) // 空证据列表
                                .build()
                ))
                .build();
        assertFalse(linter.verify(r3, graph), "Driver 的 evidence_ids 为空，应校验失败");
    }

    @Test
    @DisplayName("verify — CounterEvidence 校验异常流 (校验失败)")
    void testCounterEvidenceFailure() {
        // 1. claim 缺失引用
        WhyResponse r1 = WhyResponse.builder()
                .summary("核心摘要句一 [trigger-test]。")
                .drivers(List.of(WhyResponse.Driver.builder().claim("主张 [whale-move]").evidenceIds(List.of("whale-move")).build()))
                .counterEvidence(List.of(
                        WhyResponse.CounterEvidence.builder()
                                .claim("反向信号但缺失中括号引用")
                                .evidenceIds(List.of("model-predict"))
                                .build()
                ))
                .build();
        assertFalse(linter.verify(r1, graph), "CounterEvidence 主张缺失引用，应校验失败");

        // 2. evidence_ids 引用了非法节点
        WhyResponse r2 = WhyResponse.builder()
                .summary("核心摘要句一 [trigger-test]。")
                .drivers(List.of(WhyResponse.Driver.builder().claim("主张 [whale-move]").evidenceIds(List.of("whale-move")).build()))
                .counterEvidence(List.of(
                        WhyResponse.CounterEvidence.builder()
                                .claim("反向信号引用 [model-predict]")
                                .evidenceIds(List.of("fake-model-predict"))
                                .build()
                ))
                .build();
        assertFalse(linter.verify(r2, graph), "CounterEvidence 中的 evidence_ids 包含非法节点，应校验失败");
    }

    @Test
    @DisplayName("verify — Analogy 相似案例不存在 (校验失败)")
    void testAnalogyFakeCaseId() {
        WhyResponse response = WhyResponse.builder()
                .summary("市场突发剧烈异动 [trigger-test]。")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("巨鲸转账 [whale-move]。")
                                .evidenceIds(List.of("whale-move"))
                                .confidence(0.85)
                                .build()
                ))
                .analogies(List.of(
                        WhyResponse.Analogy.builder()
                                .caseId("fake-case-id")
                                .similarity(0.9)
                                .build()
                ))
                .build();

        assertFalse(linter.verify(response, graph), "Analogy 引用了虚假历史案例节点，应当校验失败");
    }

    @Test
    @DisplayName("verify — Null 边界与空数据测试 (安全校验失败)")
    void testNullInputs() {
        assertFalse(linter.verify(null, graph), "WhyResponse 为 null 应当返回 false");
        assertFalse(linter.verify(new WhyResponse(), null), "EvidenceGraph 为 null 应当返回 false");

        WhyResponse emptySummary = WhyResponse.builder().summary("").build();
        assertFalse(linter.verify(emptySummary, graph), "Summary 为空串应当校验失败");
    }
}
