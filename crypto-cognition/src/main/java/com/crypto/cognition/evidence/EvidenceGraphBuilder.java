package com.crypto.cognition.evidence;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.OnChainTransferEvent;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.cognition.evidence.model.*;
import com.crypto.cognition.evidence.source.*;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * 证据图谱构建器。
 * <p>
 * 使用 Java 21 虚拟线程池并发抓取 8 路市场多维数据源，
 * 每路设置 750ms 硬超时；整体延迟仍取决于调度与下游取消响应，不在源码中虚构 P95 承诺。
 * 抓取结束后，提取数据点组装为证据图节点（EvidenceNode），
 * 只连接调查关联与来源实测的案例相似关系，不根据节点存在推断因果或时序。
 * </p>
 * @see EvidenceGraph
 * @see MarketEvent
 */
@Slf4j
@Component
public final class EvidenceGraphBuilder {

    private final KlineSource klineSource;
    private final OrderbookSource orderbookSource;
    private final TradeSource tradeSource;
    private final OnChainEventSource onChainEventSource;
    private final FeatureSource featureSource;
    private final CaseLibrarySource caseLibrarySource;
    private final ModelPredictionSource modelPredictionSource;
    private final SuspectSource suspectSource;
    private final ObjectMapper objectMapper;

    /** 受控并发调度器：最多同时执行 8 个数据源查询，避免请求洪峰耗尽连接与线程。 */
    private final ExecutorService executor = new ThreadPoolExecutor(
            8, 8, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64),
            Thread.ofVirtual().name("evidence-source-", 0).factory(),
            new ThreadPoolExecutor.AbortPolicy());
    /** 超时调度器；超时会中断底层查询任务，而不是只完成外层 Future。 */
    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("evidence-timeout-", 0).factory());

    /** 单路收集任务的硬性超时预算 (毫秒) */
    private static final long TIMEOUT_MS = 750;

    private <T> CompletableFuture<T> collect(Supplier<T> supplier, T fallback, String label,
                                            EvidenceGraph graph, NodeType type) {
        var budget = CognitionRequestBudget.current();
        long limitNanos = TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        long timeoutNanos = budget == null ? limitNanos : Math.min(limitNanos, budget.remainingNanos());
        CompletableFuture<T> result = new CompletableFuture<>();
        Future<?> running;
        try {
            running = executor.submit(() -> {
                try {
                    result.complete(budget == null ? supplier.get() : budget.run(supplier));
                } catch (Throwable error) {
                    result.completeExceptionally(error);
                }
            });
        } catch (RejectedExecutionException rejected) {
            graph.recordCollectionStatus(type, "BUSY");
            recordSourceDegraded(type, "BUSY");
            log.warn("并发收集器 - {} 当前已满，使用降级值", label);
            return CompletableFuture.completedFuture(fallback);
        }
        timeoutScheduler.schedule(() -> {
            if (result.completeExceptionally(new TimeoutException(label + " timed out"))) {
                running.cancel(true);
            }
        }, timeoutNanos, TimeUnit.NANOSECONDS);
        return result.handle((value, error) -> {
            if (error == null) {
                boolean unavailable = value == null || (value instanceof Map<?, ?> map
                        && (Boolean.FALSE.equals(map.get("available")) || map.containsKey("error")));
                boolean empty = value instanceof Collection<?> list && list.isEmpty()
                        || value instanceof Map<?, ?> map && map.isEmpty();
                String status = unavailable ? "UNAVAILABLE" : empty ? "EMPTY" : "RETURNED";
                graph.recordCollectionStatus(type, status);
                if (unavailable) {
                    recordSourceDegraded(type, status);
                }
                return unavailable ? fallback : value;
            }
            Throwable cause = error instanceof CompletionException && error.getCause() != null
                    ? error.getCause() : error;
            String status = cause instanceof TimeoutException ? "TIMEOUT" : "UNAVAILABLE";
            graph.recordCollectionStatus(type, status);
            recordSourceDegraded(type, status);
            log.warn("并发收集器 - {} 超时或异常: {}", label, cause.getClass().getSimpleName());
            return fallback;
        });
    }

    private void recordSourceDegraded(NodeType type, String status) {
        if (outcomeRecorder != null) {
            outcomeRecorder.recordEvidenceSourceDegraded(type.name(), status);
        }
    }

    @PreDestroy
    public void close() {
        timeoutScheduler.shutdownNow();
        executor.shutdownNow();
    }

    private final CognitionSidecarOutcomeRecorder outcomeRecorder;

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
        this(klineSource, orderbookSource, tradeSource, onChainEventSource, featureSource,
                caseLibrarySource, modelPredictionSource, suspectSource, objectMapper,
                (CognitionSidecarOutcomeRecorder) null);
    }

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
            ObjectMapper objectMapper,
            ObjectProvider<CognitionSidecarOutcomeRecorder> outcomeRecorderProvider) {
        this(klineSource, orderbookSource, tradeSource, onChainEventSource, featureSource,
                caseLibrarySource, modelPredictionSource, suspectSource, objectMapper,
                outcomeRecorderProvider == null ? null : outcomeRecorderProvider.getIfAvailable());
    }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
            justification = "ObjectMapper 是容器共享的序列化依赖，本类不修改其配置")
    public EvidenceGraphBuilder(
            KlineSource klineSource,
            OrderbookSource orderbookSource,
            TradeSource tradeSource,
            OnChainEventSource onChainEventSource,
            FeatureSource featureSource,
            CaseLibrarySource caseLibrarySource,
            ModelPredictionSource modelPredictionSource,
            SuspectSource suspectSource,
            ObjectMapper objectMapper,
            CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this.klineSource = klineSource;
        this.orderbookSource = orderbookSource;
        this.tradeSource = tradeSource;
        this.onChainEventSource = onChainEventSource;
        this.featureSource = featureSource;
        this.caseLibrarySource = caseLibrarySource;
        this.modelPredictionSource = modelPredictionSource;
        this.suspectSource = suspectSource;
        this.objectMapper = objectMapper;
        this.outcomeRecorder = outcomeRecorder;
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
                .provenance(trigger.getProvenance() == null ? DataProvenance.UNKNOWN : trigger.getProvenance())
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        graph.addNode(triggerNode);

        // 3. 并发抓取 8 路数据源，自带超时与部分容错防护
        CompletableFuture<List<KlineData>> klineFuture = collect(
                () -> klineSource.windowAround(trigger, 60, 30), Collections.emptyList(), "K线快照查询", graph, NodeType.KLINE_SNAPSHOT);
        CompletableFuture<Map<String, Object>> orderbookFuture = collect(
                () -> orderbookSource.latestNear(trigger), Collections.emptyMap(), "盘口快照查询", graph, NodeType.ORDERBOOK_SNAPSHOT);
        CompletableFuture<List<TradeEvent>> tradeFuture = collect(
                () -> tradeSource.burstNear(trigger, 5000L), Collections.emptyList(), "成交脉冲查询", graph, NodeType.TRADE_BURST);
        CompletableFuture<List<OnChainTransferEvent>> onChainFuture = collect(
                () -> onChainEventSource.eventsNear(trigger, Duration.ofMinutes(5)), Collections.emptyList(), "链上转账查询", graph, NodeType.ON_CHAIN_EVENT);
        CompletableFuture<Map<String, Object>> featureFuture = collect(
                () -> featureSource.snapshotAt(trigger), Collections.emptyMap(), "技术特征查询", graph, NodeType.FEATURE);
        CompletableFuture<List<Map<String, Object>>> caseFuture = collect(
                () -> caseLibrarySource.recallTop(trigger, 5), Collections.emptyList(), "历史案例查询", graph, NodeType.CASE_HISTORY);
        CompletableFuture<Map<String, Object>> predictionFuture = collect(
                () -> modelPredictionSource.predictionAt(trigger), Collections.emptyMap(), "模型预测查询", graph, NodeType.MODEL_PREDICTION);
        CompletableFuture<List<Map<String, Object>>> suspectFuture = collect(
                () -> suspectSource.suspectNear(trigger), Collections.emptyList(), "价格异常查询", graph, NodeType.PRICE_ANOMALY);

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
                    .provenance(DataProvenance.OBSERVED)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 ORDERBOOK_SNAPSHOT 节点
        String orderbookNodeId = "orderbook-" + trigger.getSymbol() + "-" + trigger.getEventId();
        if (!orderbook.isEmpty() && !Boolean.FALSE.equals(orderbook.get("available"))) {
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
                    .provenance(DataProvenance.OBSERVED)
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
                    .provenance(DataProvenance.OBSERVED)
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
                    .provenance(DataProvenance.DERIVED)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 注入 CASE_HISTORY 节点群 (可能有多个案例，各分配一个独立节点)
        Map<String, Float> caseSimilarities = new HashMap<>();
        for (int i = 0; i < cases.size(); i++) {
            Map<String, Object> caseItem = cases.get(i);
            Object caseIdObj = caseItem.getOrDefault("case_id", "case-" + trigger.getEventId() + "-" + i);
            String caseNodeId = caseIdObj.toString();
            if (graph.allNodeIds().contains(caseNodeId)) {
                caseNodeId = caseNodeId + "-" + i;
            }
            Object similarity = caseItem.get("similarity");
            if (similarity instanceof Number number && Double.isFinite(number.doubleValue())
                    && number.doubleValue() >= 0 && number.doubleValue() <= 1) {
                caseSimilarities.put(caseNodeId, number.floatValue());
            }
            graph.addNode(EvidenceNode.builder()
                    .graphId(graphId)
                    .nodeId(caseNodeId)
                    .nodeType(NodeType.CASE_HISTORY)
                    .payload(toJsonString(caseItem))
                    .relevanceScore(0.7f)
                    .provenance(DataProvenance.DERIVED)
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
                    .provenance(DataProvenance.DERIVED)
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
                    .provenance(DataProvenance.DERIVED)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build());
        }

        // 6. 连接本次调查收集的节点；缺少证明的强关系不得生成。
        linkCollectedEvidence(graph, triggerNode.getNodeId(), caseSimilarities);

        long latency = System.currentTimeMillis() - startTime;
        log.info("证据图谱构建完成: graphId={}, 节点数={}, 边数={}, 耗时={}ms",
                graph.getGraphId(), graph.nodeCount(), graph.edgeCount(), latency);

        return graph;
    }

    /**
     * 同一调查中的节点仅有检索关联；只有案例来源给出实际分数才标记相似。
     * RELATED_TO 不暗示同时发生、市场原因、模型输入身份或结论支持。
     */
    private void linkCollectedEvidence(EvidenceGraph graph, String triggerNodeId,
                                       Map<String, Float> caseSimilarities) {
        for (EvidenceNode node : graph.getNodes()) {
            if (node.getNodeId().equals(triggerNodeId)) continue;
            Float similarity = caseSimilarities.get(node.getNodeId());
            graph.addEdge(EvidenceEdge.builder()
                    .srcNodeId(triggerNodeId)
                    .dstNodeId(node.getNodeId())
                    .edgeType(similarity == null ? EdgeType.RELATED_TO : EdgeType.SIMILAR_TO)
                    .weight(similarity)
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
     * 或 {@code provenance=...} 来标注自身可信等级。缺少来源声明时返回 UNKNOWN，
     * 禁止未声明数据升级为观测事实；显式提供未知值同样按 UNKNOWN 处理。
     */
    private DataProvenance provenanceOf(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return DataProvenance.UNKNOWN;
        }
        Object synthetic = source.get("synthetic");
        if (synthetic instanceof Boolean b && b) {
            return DataProvenance.SYNTHETIC;
        }
        Object provenance = source.get("provenance");
        if (provenance instanceof String s) {
            try {
                return DataProvenance.valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalidProvenance) {
                log.warn("Unknown evidence provenance '{}'; treating as UNKNOWN", s);
                return DataProvenance.UNKNOWN;
            }
        }
        return DataProvenance.UNKNOWN;
    }
}
