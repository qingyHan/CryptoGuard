package com.crypto.cognition.why;

import com.crypto.cognition.evidence.model.DataProvenance;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.NodeType;
import com.crypto.cognition.why.model.WhyResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 本地降级模板叙事生成器。
 * <p>
 * 当大模型调用失败、超时、JSON 损坏或 Citation Linter 校验失败时启动。
 * 本组件只列出实际收到的证据节点；节点存在、来源标记与排序分数均不构成主张支持。
 * </p>
 */
@Slf4j
@Component
public class TemplateNarrative {

    /**
     * 根据图谱生成证据目录，不生成未经验证的归因。
     *
     * @param graph         当前事件的证据图谱
     * @param correlationId 本次调用的跟踪关联 ID
     * @param errorReason   触发降级的原因描述
     * @return 本地回退响应；无证据时只说明不足，不编造引用
     */
    public WhyResponse fallback(EvidenceGraph graph, String correlationId, String errorReason) {
        log.warn("正在为图谱 [{}] 启动本地降级模板生成，触发原因: {}",
                graph != null ? graph.getGraphId() : "null", errorReason);

        if (graph == null) {
            return WhyResponse.builder()
                    .summary("[降级响应] 证据数据源异常，无法构建分析摘要。")
                    .drivers(Collections.emptyList())
                    .counterEvidence(Collections.emptyList())
                    .analogies(Collections.emptyList())
                    .nodes(Collections.emptyList())
                    .model("local_template_fallback")
                    .executionPath("DETERMINISTIC_FALLBACK")
                    .degradedReason(errorReason)
                    .correlationId(correlationId)
                    .build();
        }

        // 只保留证据目录，不从节点存在或排序分数推导因果、反证或相似度。
        List<EvidenceNode> availableNodes = graph.getNodes().stream()
                .filter(n -> n.getRelevanceScore() >= 0.1f)
                .sorted((a, b) -> Float.compare(b.getRelevanceScore(), a.getRelevanceScore()))
                .collect(Collectors.toList());
        String summary = availableNodes.isEmpty()
                ? "[本地规则摘要] 没有可展示的证据节点，无法判断事件原因。"
                : "[本地规则摘要] 本次收到以下待核验节点，不据此判断市场原因、相关性或信号冲突："
                    + availableNodes.stream().map(this::describe).collect(Collectors.joining("、")) + "。";
        return WhyResponse.builder()
                .summary(summary)
                .drivers(List.of())
                .counterEvidence(List.of())
                .analogies(List.of())
                .nodes(availableNodes)
                .collectionStatus(java.util.Map.copyOf(graph.getCollectionStatus()))
                .model("local_template_fallback")
                .executionPath("DETERMINISTIC_FALLBACK")
                .degradedReason(errorReason)
                .correlationId(correlationId)
                .build();
    }

    private String describe(EvidenceNode node) {
        DataProvenance provenance = node.getProvenance();
        String source = provenance == null ? "来源未知" : switch (provenance) {
            case SYNTHETIC -> "模拟数据，非真实观测";
            case OBSERVED -> "来源标记为观测";
            case DERIVED -> "派生数据";
            case UNKNOWN -> "来源未知";
        };
        return getChineseNodeTypeName(node.getNodeType()) + "（" + source + "）[" + node.getNodeId() + "]";
    }

    private String getChineseNodeTypeName(NodeType type) {
        if (type == null) return "未知类型";
        return switch (type) {
            case MARKET_EVENT -> "触发事件记录";
            case KLINE_SNAPSHOT -> "K线窗口";
            case ORDERBOOK_SNAPSHOT -> "盘口快照";
            case TRADE_BURST -> "成交脉冲";
            case ON_CHAIN_EVENT -> "链上转账";
            case MACRO_CLOCK -> "宏观事件";
            case FEATURE -> "量化技术特征";
            case CASE_HISTORY -> "相似历史案例";
            case MODEL_PREDICTION -> "模型推理预测";
            case PRICE_ANOMALY -> "价格异常偏离";
        };
    }
}
