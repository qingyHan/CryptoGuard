package com.crypto.cognition.evidence.model;

import com.crypto.common.utils.DateTimeUtil;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 证据图容器。
 * <p>
 * 以一个市场事件（告警/信号/异常）为触发点构建的 mini knowledge graph。
 * 包含多个结构化数据节点和它们之间的因果/时序关系边。
 * 构建完成后，由 Why-Engine 消费该图生成带引用的因果叙事。
 * </p>
 *
 * <h3>核心约束（来自 1.3 战略规划 § 5.2.1）：</h3>
 * <ul>
 *   <li>每个图必须有且仅有一个触发事件（trigger）</li>
 *   <li>每个节点的 nodeId 在图内唯一</li>
 *   <li>图构建 P95 时间预算 &lt; 800ms</li>
 * </ul>
 *
 * @see EvidenceNode
 * @see EvidenceEdge
 */
@Data
@Slf4j
public class EvidenceGraph {

    /** 图的唯一标识 */
    private final String graphId;

    /** 触发该图构建的事件 ID */
    private final String triggerId;

    /** 触发事件类型（alert / signal / anomaly / arbitrage_signal） */
    private final String triggerType;

    /** 触发事件关联的交易对 */
    private final String symbol;

    /** 图中所有节点 */
    private final List<EvidenceNode> nodes = new ArrayList<>();

    /** 图中所有边 */
    private final List<EvidenceEdge> edges = new ArrayList<>();

    /** 每路查询的收集状态；RETURNED 只表示返回非空，不等于证据质量合格。 */
    private final Map<String, String> collectionStatus = new ConcurrentHashMap<>();

    /** 图创建时间 */
    private final LocalDateTime createdAt;

    /**
     * 构造一个新的证据图。
     *
     * @param graphId     图的唯一标识
     * @param triggerId   触发事件 ID
     * @param triggerType 触发事件类型
     * @param symbol      交易对符号
     */
    public EvidenceGraph(String graphId, String triggerId, String triggerType, String symbol) {
        this.graphId = graphId;
        this.triggerId = triggerId;
        this.triggerType = triggerType;
        this.symbol = symbol;
        this.createdAt = DateTimeUtil.nowUtc();
    }

    public List<EvidenceNode> getNodes() {
        return List.copyOf(nodes);
    }

    public List<EvidenceEdge> getEdges() {
        return List.copyOf(edges);
    }

    public Map<String, String> getCollectionStatus() {
        return Map.copyOf(collectionStatus);
    }

    public void recordCollectionStatus(NodeType type, String status) {
        collectionStatus.put(type.name(), status);
    }

    /**
     * 向图中添加一个节点。
     * <p>
     * 自动设置节点的 graphId 为当前图的 graphId。
     * 如果节点的 nodeId 已存在，则跳过并记录警告。
     * </p>
     *
     * @param node 待添加的节点
     */
    public void addNode(EvidenceNode node) {
        if (node == null) {
            return;
        }
        node.setGraphId(this.graphId);
        if (allNodeIds().contains(node.getNodeId())) {
            log.warn("证据图 [{}] 中已存在节点 [{}]，跳过重复添加", graphId, node.getNodeId());
            return;
        }
        nodes.add(node);
    }

    /**
     * 批量添加节点。
     *
     * @param nodeList 节点列表
     */
    public void addNodes(List<EvidenceNode> nodeList) {
        if (nodeList != null) {
            nodeList.forEach(this::addNode);
        }
    }

    /**
     * 向图中添加一条边。
     * <p>
     * 自动设置边的 graphId 为当前图的 graphId。
     * </p>
     *
     * @param edge 待添加的边
     */
    public void addEdge(EvidenceEdge edge) {
        if (edge == null) {
            return;
        }
        edge.setGraphId(this.graphId);
        edges.add(edge);
    }

    /**
     * 获取图中所有节点的 ID 集合。
     *
     * @return 节点 ID 集合（不可变）
     */
    public Set<String> allNodeIds() {
        return nodes.stream()
                .map(EvidenceNode::getNodeId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 按节点类型过滤节点。
     *
     * @param type 节点类型
     * @return 匹配类型的节点列表
     */
    public List<EvidenceNode> nodesByType(NodeType type) {
        return nodes.stream()
                .filter(n -> n.getNodeType() == type)
                .collect(Collectors.toList());
    }

    /**
     * 获取按相关度评分降序排列的 Top-K 节点。
     *
     * @param k 返回的最大节点数
     * @return 按相关度降序排列的前 k 个节点
     */
    public List<EvidenceNode> getTopKByRelevance(int k) {
        return nodes.stream()
                .sorted(Comparator.comparingDouble(EvidenceNode::getRelevanceScore).reversed())
                .limit(Math.max(0, k))
                .collect(Collectors.toList());
    }

    /**
     * 获取图中节点总数。
     *
     * @return 节点数量
     */
    public int nodeCount() {
        return nodes.size();
    }

    /**
     * 获取图中边总数。
     *
     * @return 边数量
     */
    public int edgeCount() {
        return edges.size();
    }
}
