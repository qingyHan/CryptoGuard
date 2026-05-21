package com.crypto.cognition.evidence.store;

import com.crypto.cognition.evidence.model.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 基于 ClickHouse 的证据图持久化实现。
 * <p>
 * 使用 {@code cog_evidence_nodes} 和 {@code cog_evidence_edges} 两张表
 * 存储证据图的节点和边。阶段 1 通过双表 JOIN 模拟图查询，
 * 阶段 3 视图遍历查询占比决定是否迁移到 Neo4j。
 * </p>
 *
 * @see EvidenceStore
 */
@Slf4j
@Repository
public class ClickHouseEvidenceStore implements EvidenceStore {

    private static final String INSERT_NODE_SQL =
            "INSERT INTO cog_evidence_nodes (graph_id, node_id, node_type, payload, relevance_score) VALUES (?, ?, ?, ?, ?)";

    private static final String INSERT_EDGE_SQL =
            "INSERT INTO cog_evidence_edges (graph_id, src_node_id, dst_node_id, edge_type, weight) VALUES (?, ?, ?, ?, ?)";

    private static final String SELECT_NODES_SQL =
            "SELECT graph_id, node_id, node_type, payload, relevance_score, created_at " +
            "FROM cog_evidence_nodes WHERE graph_id = ? ORDER BY relevance_score DESC";

    private static final String SELECT_NODES_BY_TYPE_SQL =
            "SELECT graph_id, node_id, node_type, payload, relevance_score, created_at " +
            "FROM cog_evidence_nodes WHERE graph_id = ? AND node_type = ? ORDER BY relevance_score DESC";

    private static final String SELECT_EDGES_SQL =
            "SELECT graph_id, src_node_id, dst_node_id, edge_type, weight, created_at " +
            "FROM cog_evidence_edges WHERE graph_id = ? ORDER BY weight DESC";

    private final JdbcTemplate clickHouseJdbcTemplate;

    public ClickHouseEvidenceStore(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    @Override
    public String save(EvidenceGraph graph) {
        log.info("持久化证据图: graphId={}, 节点数={}, 边数={}",
                graph.getGraphId(), graph.nodeCount(), graph.edgeCount());

        // 批量写入节点
        List<Object[]> nodeParams = new ArrayList<>();
        for (EvidenceNode node : graph.getNodes()) {
            nodeParams.add(new Object[]{
                    graph.getGraphId(),
                    node.getNodeId(),
                    node.getNodeType().name(),
                    node.getPayload(),
                    node.getRelevanceScore()
            });
        }
        if (!nodeParams.isEmpty()) {
            clickHouseJdbcTemplate.batchUpdate(INSERT_NODE_SQL, nodeParams);
        }

        // 批量写入边
        List<Object[]> edgeParams = new ArrayList<>();
        for (EvidenceEdge edge : graph.getEdges()) {
            edgeParams.add(new Object[]{
                    graph.getGraphId(),
                    edge.getSrcNodeId(),
                    edge.getDstNodeId(),
                    edge.getEdgeType().name(),
                    edge.getWeight()
            });
        }
        if (!edgeParams.isEmpty()) {
            clickHouseJdbcTemplate.batchUpdate(INSERT_EDGE_SQL, edgeParams);
        }

        log.debug("证据图持久化完成: graphId={}", graph.getGraphId());
        return graph.getGraphId();
    }

    @Override
    public Optional<EvidenceGraph> load(String graphId) {
        List<EvidenceNode> nodes = clickHouseJdbcTemplate.query(
                SELECT_NODES_SQL, (rs, rowNum) -> mapNode(rs), graphId);

        if (nodes.isEmpty()) {
            log.debug("证据图不存在: graphId={}", graphId);
            return Optional.empty();
        }

        List<EvidenceEdge> edges = clickHouseJdbcTemplate.query(
                SELECT_EDGES_SQL, (rs, rowNum) -> mapEdge(rs), graphId);

        // 从首个节点的 payload 中恢复触发信息（简化实现）
        EvidenceGraph graph = new EvidenceGraph(graphId, graphId, "restored", "unknown");
        nodes.forEach(graph::addNode);
        edges.forEach(graph::addEdge);

        log.debug("证据图加载完成: graphId={}, 节点数={}, 边数={}",
                graphId, graph.nodeCount(), graph.edgeCount());
        return Optional.of(graph);
    }

    @Override
    public List<EvidenceNode> nodesByType(String graphId, NodeType type) {
        return clickHouseJdbcTemplate.query(
                SELECT_NODES_BY_TYPE_SQL, (rs, rowNum) -> mapNode(rs), graphId, type.name());
    }

    @Override
    public List<EvidenceEdge> edges(String graphId) {
        return clickHouseJdbcTemplate.query(
                SELECT_EDGES_SQL, (rs, rowNum) -> mapEdge(rs), graphId);
    }

    private EvidenceNode mapNode(ResultSet rs) throws SQLException {
        return EvidenceNode.builder()
                .graphId(rs.getString("graph_id"))
                .nodeId(rs.getString("node_id"))
                .nodeType(NodeType.valueOf(rs.getString("node_type")))
                .payload(rs.getString("payload"))
                .relevanceScore(rs.getFloat("relevance_score"))
                .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                .build();
    }

    private EvidenceEdge mapEdge(ResultSet rs) throws SQLException {
        return EvidenceEdge.builder()
                .graphId(rs.getString("graph_id"))
                .srcNodeId(rs.getString("src_node_id"))
                .dstNodeId(rs.getString("dst_node_id"))
                .edgeType(EdgeType.valueOf(rs.getString("edge_type")))
                .weight(rs.getFloat("weight"))
                .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                .build();
    }
}
