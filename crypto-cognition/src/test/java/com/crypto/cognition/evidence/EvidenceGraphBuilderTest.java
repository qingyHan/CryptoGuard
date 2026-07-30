package com.crypto.cognition.evidence;

import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.common.entity.TradeEvent;
import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.evidence.source.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link EvidenceGraphBuilder} 单元测试类。
 * <p>
 * 验证 7 路并行数据收集、超时控制（TIMEOUT_MS = 750）、单路异常容错以及语义边推断规则。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("EvidenceGraphBuilder — 证据图谱构建器")
class EvidenceGraphBuilderTest {

    @Mock
    private KlineSource klineSource;
    @Mock
    private OrderbookSource orderbookSource;
    @Mock
    private TradeSource tradeSource;
    @Mock
    private OnChainEventSource onChainEventSource;
    @Mock
    private FeatureSource featureSource;
    @Mock
    private CaseLibrarySource caseLibrarySource;
    @Mock
    private ModelPredictionSource modelPredictionSource;
    @Mock
    private SuspectSource suspectSource;

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    private EvidenceGraphBuilder builder;

    private MarketEvent trigger;

    @BeforeEach
    void setUp() {
        builder = new EvidenceGraphBuilder(
                klineSource,
                orderbookSource,
                tradeSource,
                onChainEventSource,
                featureSource,
                caseLibrarySource,
                modelPredictionSource,
                suspectSource,
                objectMapper
        );

        trigger = MarketEvent.builder()
                .eventId("evt-10086")
                .eventType("ALERT_VOLUME_BURST")
                .symbol("BTC_USDT")
                .triggerTime(LocalDateTime.now())
                .message("BTC 交易量发生异常脉冲")
                .payloadJson("{\"threshold\": 1500}")
                .build();
    }

    /**
     * 构建正常的数据响应桩
     */
    private List<KlineData> createMockKlines() {
        return List.of(
                KlineData.builder()
                        .symbol("BTC_USDT")
                        .interval("1m")
                        .openTime(LocalDateTime.now().minusMinutes(1))
                        .closeTime(LocalDateTime.now())
                        .open(new BigDecimal("60000"))
                        .high(new BigDecimal("60500"))
                        .low(new BigDecimal("59900"))
                        .close(new BigDecimal("60300"))
                        .volume(new BigDecimal("50"))
                        .trades(120)
                        .build()
        );
    }

    private Map<String, Object> createMockOrderbook() {
        return Map.of(
                "symbol", "BTC_USDT",
                "asks", List.of(Map.of("price", 60310, "size", 1.5)),
                "bids", List.of(Map.of("price", 60290, "size", 2.1))
        );
    }

    private List<TradeEvent> createMockTrades() {
        return List.of(
                TradeEvent.builder()
                        .symbol("BTC_USDT")
                        .eventType("trade")
                        .eventTime(System.currentTimeMillis())
                        .tradeTime(System.currentTimeMillis())
                        .price(new BigDecimal("60300"))
                        .quantity(new BigDecimal("3.5"))
                        .build()
        );
    }

    private List<OnChainTransferEvent> createMockOnChains() {
        return List.of(
                OnChainTransferEvent.builder()
                        .chain("ethereum")
                        .txHash("0xabc123")
                        .asset("USDT")
                        .stdSymbol("USDT")
                        .amount(new BigDecimal("1000000"))
                        .amountUsd(new BigDecimal("1000000"))
                        .blockTime(LocalDateTime.now())
                        .build()
        );
    }

    private Map<String, Object> createMockFeature() {
        return Map.of(
                "symbol", "BTC_USDT",
                "rsi_14", 72.5,
                "macd_diff", 120.4
        );
    }

    private List<Map<String, Object>> createMockCases() {
        return List.of(
                Map.of(
                        "case_id", "case-2024-001",
                        "similarity", 0.88,
                        "description", "2024年某次大额充值导致的脉冲抛售"
                )
        );
    }

    private Map<String, Object> createMockPrediction() {
        return Map.of(
                "symbol", "BTC_USDT",
                "direction", "DOWN",
                "probability", 0.85
        );
    }

    private List<Map<String, Object>> createMockSuspects() {
        return List.of(
                Map.of(
                        "event_id", "suspect-evt-10086",
                        "timestamp", LocalDateTime.now().toString(),
                        "symbol", "BTC_USDT",
                        "suspect_source", "OKX",
                        "deviation_sigma", 3.2
                )
        );
    }

    @Test
    @DisplayName("buildFor — 全链路正常，组装完整证据图谱")
    void testBuildForSuccess() {
        // 设置 Mock 数据
        when(klineSource.windowAround(any(), anyInt(), anyInt())).thenReturn(createMockKlines());
        when(orderbookSource.latestNear(any())).thenReturn(createMockOrderbook());
        when(tradeSource.burstNear(any(), anyLong())).thenReturn(createMockTrades());
        when(onChainEventSource.eventsNear(any(), any())).thenReturn(createMockOnChains());
        when(featureSource.snapshotAt(any())).thenReturn(createMockFeature());
        when(caseLibrarySource.recallTop(any(), anyInt())).thenReturn(createMockCases());
        when(modelPredictionSource.predictionAt(any())).thenReturn(createMockPrediction());
        when(suspectSource.suspectNear(any())).thenReturn(createMockSuspects());

        // 执行构建
        EvidenceGraph graph = builder.buildFor(trigger);

        // 验证基本元数据
        assertNotNull(graph);
        assertEquals("graph-evt-10086", graph.getGraphId());
        assertEquals("evt-10086", graph.getTriggerId());
        assertEquals("ALERT_VOLUME_BURST", graph.getTriggerType());
        assertEquals("BTC_USDT", graph.getSymbol());

        // 验证节点生成（8个外部源 + 1个触发事件本身 = 9个节点）
        assertEquals(9, graph.nodeCount());
        assertTrue(graph.allNodeIds().contains("trigger-evt-10086"));
        assertTrue(graph.allNodeIds().contains("kline-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("orderbook-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("trade-burst-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("onchain-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("feature-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("case-2024-001"));
        assertTrue(graph.allNodeIds().contains("prediction-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("suspect-BTC_USDT-evt-10086"));

        // 验证语义边生成和权重
        // 规则 1, 2, 3: TRIGGERED_BY
        verifyEdge(graph, "trigger-evt-10086", "trade-burst-BTC_USDT-evt-10086", EdgeType.TRIGGERED_BY, 0.9f);
        verifyEdge(graph, "trigger-evt-10086", "onchain-BTC_USDT-evt-10086", EdgeType.TRIGGERED_BY, 0.85f);
        verifyEdge(graph, "trigger-evt-10086", "prediction-BTC_USDT-evt-10086", EdgeType.TRIGGERED_BY, 0.8f);

        // 规则 4: MODEL_PREDICTION DERIVED_FROM FEATURE
        verifyEdge(graph, "prediction-BTC_USDT-evt-10086", "feature-BTC_USDT-evt-10086", EdgeType.DERIVED_FROM, 0.95f);

        // 规则 5: FEATURE DERIVED_FROM KLINE_SNAPSHOT
        verifyEdge(graph, "feature-BTC_USDT-evt-10086", "kline-BTC_USDT-evt-10086", EdgeType.DERIVED_FROM, 0.9f);

        // 规则 6: KLINE_SNAPSHOT CO_OCCURRED_WITH ORDERBOOK_SNAPSHOT
        verifyEdge(graph, "kline-BTC_USDT-evt-10086", "orderbook-BTC_USDT-evt-10086", EdgeType.CO_OCCURRED_WITH, 0.75f);

        // 规则 7: MARKET_EVENT SIMILAR_TO CASE_HISTORY
        verifyEdge(graph, "trigger-evt-10086", "case-2024-001", EdgeType.SIMILAR_TO, 0.8f);

        // 规则 8: ON_CHAIN_EVENT PRECEDES TRADE_BURST
        verifyEdge(graph, "onchain-BTC_USDT-evt-10086", "trade-burst-BTC_USDT-evt-10086", EdgeType.PRECEDES, 0.8f);

        // 规则 9: MARKET_EVENT CO_OCCURRED_WITH PRICE_ANOMALY
        verifyEdge(graph, "trigger-evt-10086", "suspect-BTC_USDT-evt-10086", EdgeType.CO_OCCURRED_WITH, 0.85f);
    }

    @Test
    @DisplayName("buildFor — 部分源查询超时，其他源正常返回健康子图")
    void testBuildForTimeout() {
        // 设置超时的 Mock 数据，让 klineSource 和 onChainEventSource 模拟超时 (超过 750ms 控制时间)
        when(klineSource.windowAround(any(), anyInt(), anyInt())).thenAnswer(invocation -> {
            Thread.sleep(1200); // 超过 750ms 超时限制
            return createMockKlines();
        });
        when(onChainEventSource.eventsNear(any(), any())).thenAnswer(invocation -> {
            Thread.sleep(1200); // 超过 750ms 超时限制
            return createMockOnChains();
        });

        // 正常返回的源
        when(orderbookSource.latestNear(any())).thenReturn(createMockOrderbook());
        when(tradeSource.burstNear(any(), anyLong())).thenReturn(createMockTrades());
        when(featureSource.snapshotAt(any())).thenReturn(createMockFeature());
        when(caseLibrarySource.recallTop(any(), anyInt())).thenReturn(createMockCases());
        when(modelPredictionSource.predictionAt(any())).thenReturn(createMockPrediction());
        when(suspectSource.suspectNear(any())).thenReturn(createMockSuspects());

        long startTime = System.currentTimeMillis();
        EvidenceGraph graph = builder.buildFor(trigger);
        long duration = System.currentTimeMillis() - startTime;

        // 验证整体时延，受 750ms 超时控制加持，总耗时应在合理的 P95 时延之内
        assertTrue(duration < 950, "并发查询超时控制应在 950ms 内完成，实际耗时: " + duration + "ms");

        // 验证节点生成（8个源中 2个超时，返回空，因此剩余 6个源 + 1个触发事件 = 7个节点）
        assertNotNull(graph);
        assertEquals(7, graph.nodeCount());
        assertTrue(graph.allNodeIds().contains("trigger-evt-10086"));
        assertTrue(graph.allNodeIds().contains("orderbook-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("trade-burst-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("feature-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("case-2024-001"));
        assertTrue(graph.allNodeIds().contains("prediction-BTC_USDT-evt-10086"));
        assertTrue(graph.allNodeIds().contains("suspect-BTC_USDT-evt-10086"));

        // 超时的数据节点不应该被添加到图谱中
        assertFalse(graph.allNodeIds().contains("kline-BTC_USDT-evt-10086"));
        assertFalse(graph.allNodeIds().contains("onchain-BTC_USDT-evt-10086"));

        // 验证部分语义边。由于缺失 kline 和 onchain 节点，相关联的边应该被优雅地跳过
        verifyEdge(graph, "trigger-evt-10086", "trade-burst-BTC_USDT-evt-10086", EdgeType.TRIGGERED_BY, 0.9f);
        verifyEdge(graph, "prediction-BTC_USDT-evt-10086", "feature-BTC_USDT-evt-10086", EdgeType.DERIVED_FROM, 0.95f);

        // 缺失的边验证
        assertFalse(hasEdge(graph, "feature-BTC_USDT-evt-10086", "kline-BTC_USDT-evt-10086"));
        assertFalse(hasEdge(graph, "onchain-BTC_USDT-evt-10086", "trade-burst-BTC_USDT-evt-10086"));
    }

    @Test
    @DisplayName("buildFor — 部分源抛出 RuntimeException，健壮吸收并构建剩余节点")
    void testBuildForPartialFailure() {
        // 模拟 orderbookSource 出现异常
        when(orderbookSource.latestNear(any())).thenThrow(new RuntimeException("ClickHouse 磁盘瞬时故障！"));

        // 其他源正常返回
        when(klineSource.windowAround(any(), anyInt(), anyInt())).thenReturn(createMockKlines());
        when(tradeSource.burstNear(any(), anyLong())).thenReturn(createMockTrades());
        when(onChainEventSource.eventsNear(any(), any())).thenReturn(createMockOnChains());
        when(featureSource.snapshotAt(any())).thenReturn(createMockFeature());
        when(caseLibrarySource.recallTop(any(), anyInt())).thenReturn(createMockCases());
        when(modelPredictionSource.predictionAt(any())).thenReturn(createMockPrediction());
        when(suspectSource.suspectNear(any())).thenReturn(createMockSuspects());

        // 执行构建，不能抛出异常，必须平稳吸收
        EvidenceGraph graph = assertDoesNotThrow(() -> builder.buildFor(trigger));

        // 验证节点生成（8个源中 1个挂掉，剩余 7个源 + 1个触发事件 = 8个节点）
        assertNotNull(graph);
        assertEquals(8, graph.nodeCount());
        assertTrue(graph.allNodeIds().contains("trigger-evt-10086"));
        assertTrue(graph.allNodeIds().contains("kline-BTC_USDT-evt-10086"));
        assertFalse(graph.allNodeIds().contains("orderbook-BTC_USDT-evt-10086")); // 故障节点被静默剔除
        assertTrue(graph.allNodeIds().contains("suspect-BTC_USDT-evt-10086"));

        // 验证未受影响的语义边仍然正常推断出
        verifyEdge(graph, "kline-BTC_USDT-evt-10086", "orderbook-BTC_USDT-evt-10086", EdgeType.CO_OCCURRED_WITH, 0.75f); // 目标节点不存在，边不应该生成！
        assertFalse(hasEdge(graph, "kline-BTC_USDT-evt-10086", "orderbook-BTC_USDT-evt-10086"));
        verifyEdge(graph, "onchain-BTC_USDT-evt-10086", "trade-burst-BTC_USDT-evt-10086", EdgeType.PRECEDES, 0.8f);
        verifyEdge(graph, "trigger-evt-10086", "suspect-BTC_USDT-evt-10086", EdgeType.CO_OCCURRED_WITH, 0.85f);
    }

    @Test
    @DisplayName("buildFor — 未知 provenance 不得升级为真实观测")
    void unknownProvenanceIsConservativelySynthetic() {
        when(klineSource.windowAround(any(), anyInt(), anyInt())).thenReturn(List.of());
        when(orderbookSource.latestNear(any())).thenReturn(Map.of(
                "symbol", "BTC_USDT",
                "provenance", "UNTRUSTED_UNKNOWN",
                "asks", List.of(),
                "bids", List.of()));
        when(tradeSource.burstNear(any(), anyLong())).thenReturn(List.of());
        when(onChainEventSource.eventsNear(any(), any())).thenReturn(List.of());
        when(featureSource.snapshotAt(any())).thenReturn(Map.of());
        when(caseLibrarySource.recallTop(any(), anyInt())).thenReturn(List.of());
        when(modelPredictionSource.predictionAt(any())).thenReturn(Map.of());
        when(suspectSource.suspectNear(any())).thenReturn(List.of());

        EvidenceNode orderbookNode = builder.buildFor(trigger).nodesByType(NodeType.ORDERBOOK_SNAPSHOT).getFirst();

        assertEquals(DataProvenance.SYNTHETIC, orderbookNode.getProvenance());
    }

    @Test
    @DisplayName("buildFor — 时序与因果边推断细粒度校验")
    void testEdgeInferenceRules() {
        // 设置全部 Mock 数据
        when(klineSource.windowAround(any(), anyInt(), anyInt())).thenReturn(createMockKlines());
        when(orderbookSource.latestNear(any())).thenReturn(createMockOrderbook());
        when(tradeSource.burstNear(any(), anyLong())).thenReturn(createMockTrades());
        when(onChainEventSource.eventsNear(any(), any())).thenReturn(createMockOnChains());
        when(featureSource.snapshotAt(any())).thenReturn(createMockFeature());
        when(caseLibrarySource.recallTop(any(), anyInt())).thenReturn(createMockCases());
        when(modelPredictionSource.predictionAt(any())).thenReturn(createMockPrediction());
        when(suspectSource.suspectNear(any())).thenReturn(createMockSuspects());

        EvidenceGraph graph = builder.buildFor(trigger);

        // 详细断言特定边是否存在，防止推理逻辑有偏
        // 验证因果链：ON_CHAIN_EVENT -> PRECEDES -> TRADE_BURST
        Optional<EvidenceEdge> edgeOpt = findEdge(graph, "onchain-BTC_USDT-evt-10086", "trade-burst-BTC_USDT-evt-10086");
        assertTrue(edgeOpt.isPresent());
        assertEquals(EdgeType.PRECEDES, edgeOpt.get().getEdgeType());
        assertEquals(0.8f, edgeOpt.get().getWeight(), 0.001);

        // 验证从属派生链：MODEL_PREDICTION -> DERIVED_FROM -> FEATURE -> DERIVED_FROM -> KLINE_SNAPSHOT
        Optional<EvidenceEdge> predToFeat = findEdge(graph, "prediction-BTC_USDT-evt-10086", "feature-BTC_USDT-evt-10086");
        assertTrue(predToFeat.isPresent());
        assertEquals(EdgeType.DERIVED_FROM, predToFeat.get().getEdgeType());
        assertEquals(0.95f, predToFeat.get().getWeight(), 0.001);

        Optional<EvidenceEdge> featToKline = findEdge(graph, "feature-BTC_USDT-evt-10086", "kline-BTC_USDT-evt-10086");
        assertTrue(featToKline.isPresent());
        assertEquals(EdgeType.DERIVED_FROM, featToKline.get().getEdgeType());
        assertEquals(0.9f, featToKline.get().getWeight(), 0.001);

        // 验证规则 9 边
        Optional<EvidenceEdge> triggerToSuspect = findEdge(graph, "trigger-evt-10086", "suspect-BTC_USDT-evt-10086");
        assertTrue(triggerToSuspect.isPresent());
        assertEquals(EdgeType.CO_OCCURRED_WITH, triggerToSuspect.get().getEdgeType());
        assertEquals(0.85f, triggerToSuspect.get().getWeight(), 0.001);
    }

    // --- 辅助验证工具方法 ---

    private Optional<EvidenceEdge> findEdge(EvidenceGraph graph, String src, String dst) {
        return graph.getEdges().stream()
                .filter(e -> e.getSrcNodeId().equals(src) && e.getDstNodeId().equals(dst))
                .findFirst();
    }

    private boolean hasEdge(EvidenceGraph graph, String src, String dst) {
        return findEdge(graph, src, dst).isPresent();
    }

    private void verifyEdge(EvidenceGraph graph, String src, String dst, EdgeType type, float weight) {
        Optional<EvidenceEdge> edgeOpt = findEdge(graph, src, dst);
        if (graph.allNodeIds().contains(src) && graph.allNodeIds().contains(dst)) {
            assertTrue(edgeOpt.isPresent(), String.format("应该存在从 %s 指向 %s 的边", src, dst));
            assertEquals(type, edgeOpt.get().getEdgeType());
            assertEquals(weight, edgeOpt.get().getWeight(), 0.001);
        } else {
            assertFalse(edgeOpt.isPresent(), String.format("节点不存在时，不应该存在从 %s 指向 %s 的边", src, dst));
        }
    }
}
