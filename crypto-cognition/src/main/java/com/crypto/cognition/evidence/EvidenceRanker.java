package com.crypto.cognition.evidence;

import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 证据节点相关度排序器。
 * <p>
 * 按 {@link EvidenceNode#getRelevanceScore()} 降序筛选 Top-K 节点，
 * 并过滤掉低于噪声阈值（默认 0.1）的节点。
 * 输出结果直接用于 Why-Engine 的 Prompt 模板填充。
 * </p>
 *
 * @see EvidenceGraph#getTopKByRelevance(int)
 */
@Slf4j
@Component
public class EvidenceRanker {

    /** 噪声过滤阈值：低于此相关度评分的节点将被过滤 */
    private static final float NOISE_THRESHOLD = 0.1f;

    /**
     * 从证据图中选出相关度最高的 Top-K 节点。
     * <p>
     * 执行顺序：
     * <ol>
     *   <li>过滤掉 relevanceScore &lt; NOISE_THRESHOLD 的噪声节点</li>
     *   <li>按 relevanceScore 降序排序</li>
     *   <li>截取前 k 个</li>
     * </ol>
     * </p>
     *
     * @param graph 证据图
     * @param k     最大返回数量（默认 12）
     * @return 按相关度降序排列的节点列表
     */
    public List<EvidenceNode> rank(EvidenceGraph graph, int k) {
        if (graph == null || graph.getNodes().isEmpty()) {
            log.debug("证据图为空或无节点，返回空列表");
            return List.of();
        }

        List<EvidenceNode> ranked = graph.getNodes().stream()
                .filter(n -> n.getRelevanceScore() >= NOISE_THRESHOLD)
                .sorted(Comparator.comparingDouble(EvidenceNode::getRelevanceScore).reversed())
                .limit(Math.max(0, k))
                .collect(Collectors.toList());

        log.debug("证据图 [{}] 排序完成：总节点 {}，噪声过滤后 {}，Top-{} 返回 {}",
                graph.getGraphId(), graph.nodeCount(),
                graph.getNodes().stream().filter(n -> n.getRelevanceScore() >= NOISE_THRESHOLD).count(),
                k, ranked.size());

        return ranked;
    }

    /**
     * 使用默认 K=12 进行排序。
     *
     * @param graph 证据图
     * @return 按相关度降序排列的前 12 个节点
     */
    public List<EvidenceNode> rank(EvidenceGraph graph) {
        return rank(graph, 12);
    }
}
