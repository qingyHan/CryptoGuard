package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.model.EvidenceEdge;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 并发构建多维度证据图谱的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class BuildEvidenceGraphTool extends AbstractTool {

    private final EvidenceGraphBuilder evidenceGraphBuilder;

    public BuildEvidenceGraphTool(EvidenceGraphBuilder evidenceGraphBuilder) {
        super(
                "build_evidence_graph",
                "并发调度 7 路数据源构建多维度证据关联图谱，返回详细的关联证据链、关联边及可信度权重。",
                250,
                1500,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}" +
                "  }," +
                "  \"required\": [\"symbol\"]" +
                "}",
                "{}"
        );
        this.evidenceGraphBuilder = evidenceGraphBuilder;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();

        // 构造虚拟 MarketEvent 传入 SPI
        MarketEvent trigger = MarketEvent.builder()
                .eventId(ctx.getCorrelationId())
                .symbol(symbol)
                .eventType("AGENT_REASONING")
                .triggerTime(ctx.getBaseTime())
                .message("智能体推理主动图谱构建请求")
                .build();

        try {
            EvidenceGraph graph = evidenceGraphBuilder.buildFor(trigger);

            ObjectNode graphNode = MAPPER.createObjectNode();
            graphNode.put("graphId", graph.getGraphId());
            graphNode.put("triggerId", graph.getTriggerId());
            graphNode.put("triggerType", graph.getTriggerType());
            graphNode.put("symbol", graph.getSymbol());

            ArrayNode nodesArray = MAPPER.createArrayNode();
            for (EvidenceNode n : graph.getNodes()) {
                ObjectNode nNode = MAPPER.createObjectNode();
                nNode.put("nodeId", n.getNodeId());
                nNode.put("nodeType", n.getNodeType().name());
                nNode.put("relevanceScore", n.getRelevanceScore());
                try {
                    nNode.set("payload", MAPPER.readTree(n.getPayload()));
                } catch (Exception e) {
                    nNode.put("payload", n.getPayload());
                }
                nodesArray.add(nNode);
            }
            graphNode.set("nodes", nodesArray);

            ArrayNode edgesArray = MAPPER.createArrayNode();
            for (EvidenceEdge e : graph.getEdges()) {
                ObjectNode eNode = MAPPER.createObjectNode();
                eNode.put("srcNodeId", e.getSrcNodeId());
                eNode.put("dstNodeId", e.getDstNodeId());
                eNode.put("edgeType", e.getEdgeType().name());
                eNode.put("weight", e.getWeight());
                edgesArray.add(eNode);
            }
            graphNode.set("edges", edgesArray);

            return success(graphNode);
        } catch (Exception e) {
            log.error("工具 build_evidence_graph 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("并发构建证据关联图谱发生异常: " + e.getMessage());
        }
    }
}
