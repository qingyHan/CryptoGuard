package com.crypto.cognition.why;

import com.crypto.cognition.evidence.model.DataProvenance;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.NodeType;
import com.crypto.cognition.why.model.WhyResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 本地降级模板叙事生成器。
 * <p>
 * 当大模型调用失败、超时、JSON 损坏或 Citation Linter 校验失败时启动。
 * 本组件不依赖任何外部模型服务，直接解析 {@link EvidenceGraph} 并根据节点相关度评分（relevanceScore）
 * 动态组装出一个完全符合引用规范（Citation Rules）的正规 {@link WhyResponse} 响应。
 * 从而保障了前端面板的绝对可用与数据可钻取交互。
 * </p>
 */
@Slf4j
@Component
public class TemplateNarrative {

    /**
     * 根据真实图谱生成高度可用的本地回退因果分析响应。
     *
     * @param graph         当前事件的证据图谱
     * @param correlationId 本次调用的跟踪关联 ID
     * @param errorReason   触发降级的原因描述
     * @return 结构完整、格式完全合规且引用 100% 有效的回退 WhyResponse 响应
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

        // 按相关度降序提取所有可用节点，去除相关度过低噪声
        List<EvidenceNode> availableNodes = graph.getNodes().stream()
                .filter(n -> n.getRelevanceScore() >= 0.1f)
                .sorted((n1, n2) -> Float.compare(n2.getRelevanceScore(), n1.getRelevanceScore()))
                .collect(Collectors.toList());

        // 如果只有 trigger 节点，创建一个极简响应
        if (availableNodes.isEmpty() || (availableNodes.size() == 1 && availableNodes.get(0).getNodeType() == NodeType.MARKET_EVENT)) {
            String triggerNodeId = "trigger-" + graph.getTriggerId();
            return WhyResponse.builder()
                    .summary(String.format("[本地规则摘要] 市场突发异动事件 %s，当前未捕获到其他强相关的多维因子 [%s]。",
                            graph.getTriggerId(), triggerNodeId))
                    .drivers(List.of(WhyResponse.Driver.builder()
                            .claim(String.format("系统监测到核心异动事件触发 [%s]。", triggerNodeId))
                            .evidenceIds(List.of(triggerNodeId))
                            .confidence(1.0)
                            .build()))
                    .counterEvidence(Collections.emptyList())
                    .analogies(Collections.emptyList())
                    .nodes(availableNodes)
                    .model("local_template_fallback")
                    .executionPath("DETERMINISTIC_FALLBACK")
                    .degradedReason(errorReason)
                    .correlationId(correlationId)
                    .build();
        }

        // 提取前 3 个最强正向因素节点作为 Drivers，且必须避开 MARKET_EVENT 节点本身
        List<EvidenceNode> driverNodes = availableNodes.stream()
                .filter(n -> n.getNodeType() != NodeType.MARKET_EVENT && n.getNodeType() != NodeType.CASE_HISTORY)
                .limit(3)
                .collect(Collectors.toList());

        List<WhyResponse.Driver> drivers = new ArrayList<>();
        StringBuilder summaryBuilder = new StringBuilder("[本地规则摘要] ");
        String triggerNodeId = "trigger-" + graph.getTriggerId();
        summaryBuilder.append(String.format("交易对 %s 突发 %s 预警事件 [%s]。",
                graph.getSymbol(), graph.getTriggerType(), triggerNodeId));

        if (!driverNodes.isEmpty()) {
            summaryBuilder.append("数据分析显示，该变动与以下因子高度共现及衍生：");
            for (int i = 0; i < driverNodes.size(); i++) {
                EvidenceNode node = driverNodes.get(i);
                String name = getChineseNodeTypeName(node.getNodeType());
                summaryBuilder.append(String.format("%s数据变动 [%s]", name, node.getNodeId()));
                if (i < driverNodes.size() - 1) {
                    summaryBuilder.append("、");
                } else {
                    summaryBuilder.append("。");
                }

                drivers.add(WhyResponse.Driver.builder()
                        .claim(String.format("分析识别到强相关的%s数据点变化 [%s]。", name, node.getNodeId()))
                        .evidenceIds(List.of(node.getNodeId()))
                        .confidence(node.getRelevanceScore())
                        .build());
            }
        } else {
            summaryBuilder.append("当前未捕获到其他直接的多维正向驱动因子。");
        }

        // 提取反面/冲突因子 (如 ModelPrediction 给出反向信号) 作为 CounterEvidence
        List<EvidenceNode> counterNodes = availableNodes.stream()
                .filter(n -> n.getNodeType() == NodeType.MODEL_PREDICTION)
                .limit(1)
                .collect(Collectors.toList());

        List<WhyResponse.CounterEvidence> counterEvidenceList = new ArrayList<>();
        for (EvidenceNode node : counterNodes) {
            counterEvidenceList.add(WhyResponse.CounterEvidence.builder()
                    .claim(String.format("机器学习模型预测值被记录，需作为辅助参考面进行对照 [%s]。", node.getNodeId()))
                    .evidenceIds(List.of(node.getNodeId()))
                    .build());
        }

        // 提取历史相似案例作为 Analogies
        List<EvidenceNode> caseNodes = availableNodes.stream()
                .filter(n -> n.getNodeType() == NodeType.CASE_HISTORY)
                .limit(2)
                .collect(Collectors.toList());

        List<WhyResponse.Analogy> analogies = new ArrayList<>();
        for (EvidenceNode node : caseNodes) {
            analogies.add(WhyResponse.Analogy.builder()
                    .caseId(node.getNodeId())
                    .postOutcomePct(null)
                    .outcomeStatus("WAITING_DATA")
                    .similarity(node.getRelevanceScore())
                    .build());
        }

        // 数据来源免责：若被引用的驱动/反证节点中含合成数据（如模拟盘口），如实披露，
        // 避免把"模拟"当成"观测"误导用户。这是去合成水分的最后一道护栏。
        // 注意：免责句本身也必须带 [node_id] 引用，否则会被 CitationLinter 判为"缺失引用"。
        List<EvidenceNode> syntheticNodes = java.util.stream.Stream.concat(driverNodes.stream(), counterNodes.stream())
                .filter(n -> n.getProvenance() == DataProvenance.SYNTHETIC)
                .distinct()
                .collect(Collectors.toList());
        if (!syntheticNodes.isEmpty()) {
            String refs = syntheticNodes.stream()
                    .map(n -> String.format("%s [%s]", getChineseNodeTypeName(n.getNodeType()), n.getNodeId()))
                    .collect(Collectors.joining("、"));
            summaryBuilder.append(String.format(
                    "其中 %s 为系统合成的模拟数据、非真实观测，相关推断仅供参考。", refs));
        }

        log.debug("本地回退降级 WhyResponse 构建完成，关联的节点引用合规。");

        return WhyResponse.builder()
                .summary(summaryBuilder.toString())
                .drivers(drivers)
                .counterEvidence(counterEvidenceList)
                .analogies(analogies)
                .nodes(availableNodes)
                .model("local_template_fallback")
                .executionPath("DETERMINISTIC_FALLBACK")
                .degradedReason(errorReason)
                .correlationId(correlationId)
                .build();
    }

    private String getChineseNodeTypeName(NodeType type) {
        return switch (type) {
            case MARKET_EVENT -> "突发异动";
            case KLINE_SNAPSHOT -> "K线窗口";
            case ORDERBOOK_SNAPSHOT -> "盘口快照";
            case TRADE_BURST -> "成交脉冲";
            case ON_CHAIN_EVENT -> "巨鲸链上转移";
            case MACRO_CLOCK -> "宏观事件";
            case FEATURE -> "量化技术特征";
            case CASE_HISTORY -> "相似历史案例";
            case MODEL_PREDICTION -> "模型推理预测";
            case PRICE_ANOMALY -> "价格异常偏离";
        };
    }
}
