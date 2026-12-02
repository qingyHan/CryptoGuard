package com.crypto.cognition.why;

import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.why.model.WhyResponse;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 认知层因果因由分析核心服务 (Why-Engine)。
 * <p>
 * Java 负责构建与排序业务证据，LLM 推理由 Python Sidecar 负责。
 * Python 不可用或返回失败时，Java 使用不调用模型的本地模板提供确定性降级。
 * </p>
 * 本类只编排 Java 拥有的证据构建、Python 主路径和确定性模板降级；不持有 HTTP 或 LLM 实现。
 */
@Slf4j
@Service
public class WhyEngineService {

    private final EvidenceGraphBuilder graphBuilder;
    private final EvidenceRanker ranker;
    private final TemplateNarrative templateNarrative;
    private final CognitionSidecarGateway sidecarGateway;
    private final CognitionSidecarOutcomeRecorder outcomeRecorder;
    private final CitationLinter citationLinter;

    /**
     * 装配证据构建、排序、Sidecar 出站端口与确定性降级策略。
     */
    @Autowired
    public WhyEngineService(
            EvidenceGraphBuilder graphBuilder,
            EvidenceRanker ranker,
            TemplateNarrative templateNarrative,
            CognitionSidecarGateway sidecarGateway,
            CognitionSidecarOutcomeRecorder outcomeRecorder,
            CitationLinter citationLinter) {
        this.graphBuilder = graphBuilder;
        this.ranker = ranker;
        this.templateNarrative = templateNarrative;
        this.sidecarGateway = sidecarGateway;
        this.outcomeRecorder = outcomeRecorder;
        this.citationLinter = citationLinter;
    }

    /** 保留轻量构造器供纯单元测试使用，生产装配使用 Spring 管理的 linter。 */
    public WhyEngineService(
            EvidenceGraphBuilder graphBuilder,
            EvidenceRanker ranker,
            TemplateNarrative templateNarrative,
            CognitionSidecarGateway sidecarGateway,
            CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this(graphBuilder, ranker, templateNarrative, sidecarGateway, outcomeRecorder, new CitationLinter());
    }

    /**
     * 对突发的预警或信号事件执行完整的因果追因与叙事构建。
     *
     * @param trigger 触发本次认知链路的 MarketEvent 实体
     * @return 结构化的因果叙事分析结果（永不为 null；最坏情况下自动触发本地降级模板响应）
     */
    public WhyResponse analyze(MarketEvent trigger) {
        long startTime = System.currentTimeMillis();
        String correlationId = "why-" + trigger.getEventId();
        log.info("Why-Engine 开始追因分析: eventId={}, symbol={}, correlationId={}",
                trigger.getEventId(), trigger.getSymbol(), correlationId);

        EvidenceGraph graph = null;
        List<EvidenceNode> rankedNodes = java.util.Collections.emptyList();
        boolean sidecarAttempted = false;
        try {
            // 阶段 1：并发构建证据图谱。
            CognitionRequestBudget.requireCurrentTime();
            graph = graphBuilder.buildFor(trigger);
            CognitionRequestBudget.requireCurrentTime();
            log.info("阶段 1 BUILD 完成：图谱节点数 {}, 边数 {}", graph.nodeCount(), graph.edgeCount());

            // 阶段 2：按相关度排序，剔除相关度低于 0.1 的噪声节点。
            rankedNodes = ranker.rank(graph, 12);
            log.info("阶段 2 RANK 完成：提取高价值相关因子数 {}", rankedNodes.size());

            // 阶段 3–4：调用 Python Sidecar 并校验返回结果。
            if (!sidecarGateway.isEnabled()) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.DISABLED);
                log.info("Python 认知引擎已关闭，直接触发本地模板优雅降级，关联ID: {}", correlationId);
                return templateNarrative.fallback(graph, correlationId, "Python engine disabled by configuration");
            }

            WhyRequestDto requestDto = WhyRequestDto.builder()
                    .trigger(trigger)
                    .rankedNodes(rankedNodes)
                    .collectionStatus(java.util.Map.copyOf(graph.getCollectionStatus()))
                    .correlationId(correlationId)
                    .build();

            sidecarAttempted = true;
            WhyResponse whyResponse = sidecarGateway.post(
                    "/api/cognition/why/analyze",
                    requestDto,
                    WhyResponse.class);
            CognitionRequestBudget.requireCurrentTime();
            if (whyResponse == null || whyResponse.getSummary() == null || whyResponse.getSummary().isBlank()) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
                return templateNarrative.fallback(graph, correlationId, "Python sidecar returned invalid response");
            }
            if (!citationLinter.verify(whyResponse, graph)) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
                return templateNarrative.fallback(graph, correlationId, "Python sidecar citation contract failed");
            }

            // 证据节点和关联 ID 由 Java 侧拥有。即使模型返回了伪造/过期节点，也必须
            // 用本次已排序图谱覆盖，避免响应脱离经过校验的事实边界。
            whyResponse.setNodes(rankedNodes);
            whyResponse.setCollectionStatus(java.util.Map.copyOf(graph.getCollectionStatus()));
            whyResponse.setCorrelationId(correlationId);
            if ("DETERMINISTIC_FALLBACK".equals(whyResponse.getExecutionPath())) {
                whyResponse.setExecutionPath("DETERMINISTIC_FALLBACK");
                String degradedReason = whyResponse.getDegradedReason();
                whyResponse.setDegradedReason(
                        degradedReason == null || degradedReason.isBlank()
                                ? "Python sidecar deterministic fallback"
                                : degradedReason);
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
                log.info("Why-Engine Sidecar 返回确定性模板降级: correlationId={}, reason={}",
                        correlationId, whyResponse.getDegradedReason());
                return whyResponse;
            }
            // 模型路径由服务端确认，不能信任模型自行声明其他执行路径。
            whyResponse.setExecutionPath("SIDECAR");
            whyResponse.setDegradedReason(null);
            
            long latencyMs = System.currentTimeMillis() - startTime;
            whyResponse.setLatencyMs(latencyMs);
            outcomeRecorder.record(
                    CognitionSidecarOutcomeRecorder.Capability.WHY_ANALYSIS,
                    CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                    CognitionSidecarOutcomeRecorder.Reason.NONE);

            log.info("Why-Engine 代理因果叙事构建顺利成功！总耗时 {}ms", latencyMs);
            return whyResponse;

        } catch (Exception e) {
            CognitionRequestBudget.requireCurrentTime();
            recordFallback(sidecarAttempted
                    ? CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED
                    : CognitionSidecarOutcomeRecorder.Reason.PRECONDITION_FAILED);
            log.warn("Why-Engine Python 主路径失败，触发确定性模板降级: correlationId={}, type={}",
                    correlationId, e.getClass().getSimpleName());
            return templateNarrative.fallback(
                    graph, correlationId, "Python sidecar failure: " + e.getClass().getSimpleName());
        }
    }

    private void recordFallback(CognitionSidecarOutcomeRecorder.Reason reason) {
        outcomeRecorder.record(
                CognitionSidecarOutcomeRecorder.Capability.WHY_ANALYSIS,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                reason);
    }

    /**
     * 用于序列化并发送至 Python 服务的 DTO 内部类。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WhyRequestDto {
        private MarketEvent trigger;
        private List<EvidenceNode> rankedNodes;
        private java.util.Map<String, String> collectionStatus;
        private String correlationId;
    }
}
