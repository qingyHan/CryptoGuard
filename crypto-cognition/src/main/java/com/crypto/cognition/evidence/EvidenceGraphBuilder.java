package com.crypto.cognition.evidence;

import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.evidence.source.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

/**
 * 证据图谱构建器。
 * <p>
 * 使用 Java 21 虚拟线程池并发抓取 7 路市场多维数据源，
 * 设定全局 P95 &lt; 800ms 的预算控制（单路 750ms 超时）。
 * 抓取结束后，提取数据点组装为证据图节点（EvidenceNode），
 * 并根据时序、微观金融逻辑和算法依赖自动推断证据图谱中的语义边（EvidenceEdge）。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 * @see EvidenceGraph
 * @see MarketEvent
 */
@Slf4j
@Component
public class EvidenceGraphBuilder {

    private final KlineSource klineSource;
    private final OrderbookSource orderbookSource;
    private final TradeSource tradeSource;
    private final OnChainEventSource onChainEventSource;
    private final FeatureSource featureSource;
    private final CaseLibrarySource caseLibrarySource;
    private final ModelPredictionSource modelPredictionSource;
    private final SuspectSource suspectSource;
    private final ObjectMapper objectMapper;

    /** 核心并发调度器：Java 21 虚拟线程池 */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    /** 单路收集任务的硬性超时预算 (毫秒) */
    private static final long TIMEOUT_MS = 750;

    @Autowired
    public EvidenceGraphBuilder(
            KlineSource klineSource,
            OrderbookSource orderbookSource,
            TradeSource tradeSource,
            OnChainEventSource onChainEventSource,
            FeatureSource featureSource,
            CaseLibrarySource caseLibrarySource,
            ModelPredictionSource modelPredictionSource,
            SuspectSource suspectSource,
            ObjectMapper objectMapper) {
        this.klineSource = klineSource;
        this.orderbookSource = orderbookSource;
        this.tradeSource = tradeSource;
        this.onChainEventSource = onChainEventSource;
        this.featureSource = featureSource;
        this.caseLibrarySource = caseLibrarySource;
        this.modelPredictionSource = modelPredictionSource;
        this.suspectSource = suspectSource;
        this.objectMapper = objectMapper;
    }

    /**
     * 为触发事件构建完整的证据图谱。
     *
     * @param trigger 触发事件
     * @return 构建出的 EvidenceGraph 实例（永远不为 null，即使部分收集器失败也会包含健康子图）
     */
    public EvidenceGraph buildFor(MarketEvent trigger) {
        long startTime = System.currentTimeMillis();
        String graphId = "graph-" + trigger.getEventId();
        log.info("开始为事件构建证据图谱: eventId={}, symbol={}, triggerTime={}",
                trigger.getEventId(), trigger.getSymbol(), trigger.getTriggerTime());

        // 1. 初始化证据图
        EvidenceGraph graph = new EvidenceGraph(graphId, trigger.getEventId(), trigger.getEventType(), trigger.getSymbol());

        // 2. 将触发事件本身作为 MARKET_EVENT 节点压入图谱
        EvidenceNode triggerNode = EvidenceNode.builder()
                .graphId(graphId)
                .nodeId("trigger-" + trigger.getEventId())
                .nodeType(NodeType.MARKET_EVENT)
                .payload(toJsonString(trigger))
                .relevanceScore(1.0f)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        graph.addNode(triggerNode);

        // 3. 并发抓取 8 路数据源，自带超时与部分容错防护
        CompletableFuture<List<KlineData>> klineFuture = CompletableFuture
                .supplyAsync(() -> klineSource.windowAround(trigger, 60, 30), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - K线快照查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyList();
                });

        CompletableFuture<Map<String, Object>> orderbookFuture = CompletableFuture
                .supplyAsync(() -> orderbookSource.latestNear(trigger), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 盘口快照查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyMap();
                });

        CompletableFuture<List<TradeEvent>> tradeFuture = CompletableFuture
                .supplyAsync(() -> tradeSource.burstNear(trigger, 5000L), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 成交脉冲查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyList();
                });

        CompletableFuture<List<OnChainTransferEvent>> onChainFuture = CompletableFuture
                .supplyAsync(() -> onChainEventSource.eventsNear(trigger, Duration.ofMinutes(5)), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 链上大额异动查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyList();
                });

        CompletableFuture<Map<String, Object>> featureFuture = CompletableFuture
                .supplyAsync(() -> featureSource.snapshotAt(trigger), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 技术特征快照查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyMap();
                });

        CompletableFuture<List<Map<String, Object>>> caseFuture = CompletableFuture
                .supplyAsync(() -> caseLibrarySource.recallTop(trigger, 5), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 历史案例库检索超时或异常: {}", ex.getMessage());
                    return Collections.emptyList();
                });

        CompletableFuture<Map<String, Object>> predictionFuture = CompletableFuture
                .supplyAsync(() -> modelPredictionSource.predictionAt(trigger), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 模型预测信息查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyMap();
                });

        CompletableFuture<List<Map<String, Object>>> suspectFuture = CompletableFuture
                .supplyAsync(() -> suspectSource.suspectNear(trigger), executor)
                .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("并发收集器 - 价格共识偏离异常查询超时或异常: {}", ex.getMessage());
                    return Collections.emptyList();
                });

        // 4. 等待所有路并发抓取结束
        try {
            CompletableFuture.allOf(
                    klineFuture, orderbookFuture, tradeFuture, onChainFuture,
                    featureFuture, caseFuture, predictionFuture, suspectFuture
            ).join();
        } catch (Exception e) {
            log.error("并发数据采集栅栏遇到严重异常: {}", e.getMessage());
        }

        // 5. 提取并组装各节点
        List<KlineData> klines = klineFuture.getNow(Collections.emptyList());
        Map<String, Object> orderbook = orderbookFuture.getNow(Collections.emptyMap());
        List<TradeEvent> trades = tradeFuture.getNow(Collections.emptyList());
        List<OnChainTransferEvent> onChains = onChainFuture.getNow(Collections.emptyList());
        Map<String, Object> feature = featureFuture.getNow(Collections.emptyMap());
        List<Map<String, Object>> cases = caseFuture.getNow(Collections.emptyList());
        Map<String, Object> prediction = predictionFuture.getNow(Collections.emptyMap());
        List<Map<String, Object>> suspects = suspectFuture.getNow(Collections.emptyList());

        // 注入 KLINE_SNAPSHOT 节点
        String klineNodeId = "kline-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!klines.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(klineNodeId)
                    .nodeType(NodeType.KLINE_SNAPSHOT)
                    .payload(toJsonString(klines))
                    .relevanceScore(0.8f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 ORDERBOOK_SNAPSHOT 节点
        String orderbookNodeId = "orderbook-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!orderbook.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(orderbookNodeId)
                    .nodeType(NodeType.ORDERBOOK_SNAPSHOT)
                    .payload(toJsonString(orderbook))
                    .relevanceScore(0.7f)
                    // 数据源可在返回体内自我声明 synthetic=true（如模拟盘口），据此标注来源等级
                    .provenance(provenanceOf(orderbook))
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 TRADE_BURST 节点
        String tradeNodeId = "trade-burst-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!trades.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(tradeNodeId)
                    .nodeType(NodeType.TRADE_BURST)
                    .payload(toJsonString(trades))
                    .relevanceScore(0.9f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 ON_CHAIN_EVENT 节点
        String onChainNodeId = "onchain-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!onChains.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(onChainNodeId)
                    .nodeType(NodeType.ON_CHAIN_EVENT)
                    .payload(toJsonString(onChains))
                    .relevanceScore(0.85f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 FEATURE 节点
        String featureNodeId = "feature-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!feature.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(featureNodeId)
                    .nodeType(NodeType.FEATURE)
                    .payload(toJsonString(feature))
                    .relevanceScore(0.75f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 CASE_HISTORY 节点群 (可能有多个案例，各分配一个独立节点)
        List<String> caseNodeIds = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            Map<String, Object> caseItem = cases.get(i);
            Object caseIdObj = caseItem.getOrDefault("case_id", "case-" + trigger.getEventId() + "-" + i);
            String caseNodeId = caseIdObj.toString();
            caseNodeIds.add(caseNodeId);
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(caseNodeId)
                    .nodeType(NodeType.CASE_HISTORY)
                    .payload(toJsonString(caseItem))
                    .relevanceScore(0.7f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 MODEL_PREDICTION 节点
        String predictionNodeId = "prediction-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!prediction.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(predictionNodeId)
                    .nodeType(NodeType.MODEL_PREDICTION)
                    .payload(toJsonString(prediction))
                    .relevanceScore(0.85f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 PRICE_ANOMALY 节点
        String suspectNodeId = "suspect-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!suspects.isEmpty()) {
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(suspectNodeId)
                    .nodeType(NodeType.PRICE_ANOMALY)
                    .payload(toJsonString(suspects))
                    .relevanceScore(0.85f)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 6. 执行拓扑边推断
        inferEdges(graph, trigger, triggerNode.getNodeId(), klineNodeId, orderbookNodeId, tradeNodeId, onChainNodeId, featureNodeId, caseNodeIds, predictionNodeId, suspectNodeId);

        long latency = System.currentTimeMillis() - startTime;
        log.info("证据图谱构建完成: graphId={}, 节点数={}, 边数={}, 耗时={}ms (P95时延预算 < 800ms)",
                graph.getGraphId(), graph.nodeCount(), graph.edgeCount(), latency);

        return graph;
    }

    /**
     * 拓扑边推理核心算法。
     * <p>
     * 严格基于多维节点时空特征及业务因果推断出因果链和时序边。
     * </p>
     */
    private void inferEdges(
            EvidenceGraph graph,
            MarketEvent trigger,
            String triggerNodeId,
            String klineNodeId,
            String orderbookNodeId,
            String tradeNodeId,
            String onChainNodeId,
            String featureNodeId,
            List<String> caseNodeIds,
            String predictionNodeId,
            String suspectNodeId) {

        Set<String> activeIds = graph.allNodeIds();

        // 规则 1：MARKET_EVENT TRIGGERED_BY 成交脉冲 (如果有成交脉冲，则建立触发关系)
        if (activeIds.contains(tradeNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(triggerNodeId)
                    .dstNodeId(tradeNodeId)
                    .edgeType(EdgeType.TRIGGERED_BY)
                    .weight(0.9f)
                    .build());
        }

        // 规则 2：MARKET_EVENT TRIGGERED_BY 链上大额转账 (若存在链上异动，通常是异动引发暴涨/事件)
        if (activeIds.contains(onChainNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(triggerNodeId)
                    .dstNodeId(onChainNodeId)
                    .edgeType(EdgeType.TRIGGERED_BY)
                    .weight(0.85f)
                    .build());
        }

        // 规则 3：MARKET_EVENT TRIGGERED_BY 模型预测 (模型预测预示了该事件的发生)
        if (activeIds.contains(predictionNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(triggerNodeId)
                    .dstNodeId(predictionNodeId)
                    .edgeType(EdgeType.TRIGGERED_BY)
                    .weight(0.8f)
                    .build());
        }

        // 规则 4：MODEL_PREDICTION DERIVED_FROM 技术指标特征 (模型输入来自特征层)
        if (activeIds.contains(predictionNodeId) && activeIds.contains(featureNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(predictionNodeId)
                    .dstNodeId(featureNodeId)
                    .edgeType(EdgeType.DERIVED_FROM)
                    .weight(0.95f)
                    .build());
        }

        // 规则 5：技术指标特征 DERIVED_FROM K线快照 (特征从K线序列中计算而来)
        if (activeIds.contains(featureNodeId) && activeIds.contains(klineNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(featureNodeId)
                    .dstNodeId(klineNodeId)
                    .edgeType(EdgeType.DERIVED_FROM)
                    .weight(0.9f)
                    .build());
        }

        // 规则 6：K线快照 CO_OCCURRED_WITH 盘口深度快照 (量价与盘口同生共存)
        if (activeIds.contains(klineNodeId) && activeIds.contains(orderbookNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(klineNodeId)
                    .dstNodeId(orderbookNodeId)
                    .edgeType(EdgeType.CO_OCCURRED_WITH)
                    .weight(0.75f)
                    .build());
        }

        // 规则 7：MARKET_EVENT SIMILAR_TO 历史相似案例
        for (String caseNodeId : caseNodeIds) {
            if (activeIds.contains(caseNodeId)) {
                graph.addEdge(EvidenceEdge.builder()
                        .srcNodeId(triggerNodeId)
                        .dstNodeId(caseNodeId)
                        .edgeType(EdgeType.SIMILAR_TO)
                        .weight(0.8f)
                        .build());
            }
        }

        // 规则 8：链上大额大额转账 PRECEDES 成交脉冲 (通常巨鲸充值到交易所发生在前，大笔撮合抛售爆量发生在后)
        if (activeIds.contains(onChainNodeId) && activeIds.contains(tradeNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(onChainNodeId)
                    .dstNodeId(tradeNodeId)
                    .edgeType(EdgeType.PRECEDES)
                    .weight(0.8f)
                    .build());
        }

        // 规则 9：MARKET_EVENT CO_OCCURRED_WITH PRICE_ANOMALY (触发事件伴随着跨所价格异常偏离)
        if (activeIds.contains(suspectNodeId)) {
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(triggerNodeId)
                    .dstNodeId(suspectNodeId)
                    .edgeType(EdgeType.CO_OCCURRED_WITH)
                    .weight(0.85f)
                    .build());
        }
    }

    private String toJsonString(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            log.error("JSON 序列化失败: {}", e.getMessage());
            return "{}";
        }
    }

    /**
     * 从数据源返回体推断证据来源等级：数据源可在 payload 里自我声明 {@code synthetic=true}
     * 或 {@code provenance=DERIVED/SYNTHETIC} 来标注自身可信等级；缺省视为真实观测（OBSERVED），
     * 但显式提供未知 provenance 时按 SYNTHETIC 保守处理，禁止脏标签升级为观测事实。
     */
    private DataProvenance provenanceOf(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return DataProvenance.OBSERVED;
        }
        Object synthetic = source.get("synthetic");
        if (synthetic instanceof Boolean b && b) {
            return DataProvenance.SYNTHETIC;
        }
        Object provenance = source.get("provenance");
        if (provenance instanceof String s) {
            try {
                return DataProvenance.valueOf(s.trim().toUpperCase());
            } catch (IllegalArgumentException invalidProvenance) {
                log.warn("Unknown evidence provenance '{}'; treating as SYNTHETIC", s);
                return DataProvenance.SYNTHETIC;
            }
        }
        return DataProvenance.OBSERVED;
    }
}
