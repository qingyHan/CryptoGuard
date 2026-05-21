package com.crypto.cognition.evidence.store;

import com.crypto.cognition.evidence.model.EvidenceEdge;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.NodeType;

import java.util.List;
import java.util.Optional;

/**
 * 证据图持久化存储接口。
 * <p>
 * 负责将 {@link EvidenceGraph} 持久化到底层存储引擎并提供查询能力。
 * 阶段 1 的实现基于 ClickHouse 两张表模拟（cog_evidence_nodes + cog_evidence_edges）。
 * 阶段 3 视图遍历查询占比决定是否迁移到 Neo4j。
 * </p>
 *
 * @see EvidenceGraph
 */
public interface EvidenceStore {

    /**
     * 持久化整张证据图（包括所有节点和边）。
     *
     * @param graph 待持久化的证据图
     * @return 存储后的图 ID
     */
    String save(EvidenceGraph graph);

    /**
     * 根据图 ID 加载完整的证据图。
     *
     * @param graphId 图的唯一标识
     * @return 完整的证据图，若不存在则返回空
     */
    Optional<EvidenceGraph> load(String graphId);

    /**
     * 按节点类型查询指定图中的节点。
     *
     * @param graphId 图的唯一标识
     * @param type    节点类型
     * @return 匹配类型的节点列表
     */
    List<EvidenceNode> nodesByType(String graphId, NodeType type);

    /**
     * 查询指定图中的所有边。
     *
     * @param graphId 图的唯一标识
     * @return 边列表
     */
    List<EvidenceEdge> edges(String graphId);
}
