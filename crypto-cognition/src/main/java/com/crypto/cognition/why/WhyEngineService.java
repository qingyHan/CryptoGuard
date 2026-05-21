package com.crypto.cognition.why;

import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.llm.*;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 认知层因果因由分析核心服务 (Why-Engine)。
 * <p>
 * 本服务实现了战略规划 § 5.2.2 规定的严密 6 阶段防御性因果叙事生命周期：
 * <ol>
 *   <li><b>BUILD</b>：并发调用 {@link EvidenceGraphBuilder} 构建多维证据图谱；</li>
 *   <li><b>RANK</b>：使用 {@link EvidenceRanker} 过滤图谱中的低相关度噪声并降序排序；</li>
 *   <li><b>TEMPLATE</b>：从 classpath 动态加载 prompt 模板并填装 JSON 化事件与特征数据；</li>
 *   <li><b>GENERATE</b>：调用 {@link LlmGateway} 执行具备 Token 审计、指数退避和 Redis 缓存的多级大模型调用；</li>
 *   <li><b>PARSE</b>：解析返回的 JSON 文本为 WhyResponse 实体，如损坏则自动启动 Fallback 降级；</li>
 *   <li><b>VERIFY</b>：使用 {@link CitationLinter} 进行强引用与虚假节点校验，失败则强制降级到本地规则摘要响应。</li>
 * </ol>
 * 本机制为智能业务链路提供了最高级别的安全防御与绝对健壮性。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class WhyEngineService {

    private final EvidenceGraphBuilder graphBuilder;
    private final EvidenceRanker ranker;
    private final LlmGateway llmGateway;
    private final CitationLinter citationLinter;
    private final TemplateNarrative templateNarrative;
    private final ObjectMapper objectMapper;

    private final String promptTemplate;

    @Autowired
    public WhyEngineService(
            EvidenceGraphBuilder graphBuilder,
            EvidenceRanker ranker,
            LlmGateway llmGateway,
            CitationLinter citationLinter,
            TemplateNarrative templateNarrative,
            ObjectMapper objectMapper) {
        this.graphBuilder = graphBuilder;
        this.ranker = ranker;
        this.llmGateway = llmGateway;
        this.citationLinter = citationLinter;
        this.templateNarrative = templateNarrative;
        this.objectMapper = objectMapper;
        this.objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        this.promptTemplate = loadPromptTemplate();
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
        try {
            // 阶段 1：BUILD - 并并发构建证据图谱 (7路并行收集)
            graph = graphBuilder.buildFor(trigger);
            log.info("阶段 1 BUILD 完成：图谱节点数 {}, 边数 {}", graph.nodeCount(), graph.edgeCount());

            // 阶段 2：RANK - 对图谱节点降序排错，剔除相关度 < 0.1f 噪声节点
            List<EvidenceNode> rankedNodes = ranker.rank(graph, 12);
            log.info("阶段 2 RANK 完成：提取高价值相关因子数 {}", rankedNodes.size());

            // 阶段 3：TEMPLATE - 填充渲染 Prompt
            String renderedUserMessage = renderPrompt(trigger, rankedNodes);

            // 计算 Rendered Prompt 的 SHA-256 作为 Redis 缓存键，避免短时间相同上下文重复扣减预算与调用 LLM
            String cacheKey = sha256(renderedUserMessage);

            // 阶段 4：GENERATE - 组装并发送 LLM 网关调用
            LlmRequest llmRequest = LlmRequest.builder()
                    .purpose(LlmPurpose.WHY_ENGINE)
                    .systemPrompt("You are a professional cryptocurrency quantitative analyst. Follow the citation rules precisely.")
                    .userMessage(renderedUserMessage)
                    .budgetTokens(3000) // Why-Engine 的单次大模型调用标准预算上限
                    .temperature(0.2)   // 低温度倾向，确保高事实性与稳定的 JSON 结构输出
                    .cacheKey(cacheKey)
                    .fallbackStrategy(FallbackStrategy.TEMPLATE)
                    .correlationId(correlationId)
                    .build();

            log.info("阶段 4 GENERATE - 提交 LLM 请求");
            LlmResponse llmResponse = llmGateway.complete(llmRequest);
            long latencyMs = System.currentTimeMillis() - startTime;

            if (llmResponse.isFallbackUsed() && "local_template_fallback".equals(llmResponse.getModel())) {
                log.warn("LLM 网关整体降级为本地响应，关联ID: {}", correlationId);
                return templateNarrative.fallback(graph, correlationId, "LLM gateway fallback triggered");
            }

            // 阶段 5：PARSE - 解析大模型返回的 JSON 文本
            WhyResponse response;
            try {
                response = objectMapper.readValue(llmResponse.getContent(), WhyResponse.class);
            } catch (Exception e) {
                log.error("阶段 5 PARSE 失败：大模型输出 JSON 损坏，解析异常，关联ID: {}: {}",
                        correlationId, e.getMessage(), e);
                return templateNarrative.fallback(graph, correlationId, "JSON parse failure: " + e.getMessage());
            }

            // 阶段 6：VERIFY - 引用对齐强校验 (Citation Linter)
            log.info("阶段 6 VERIFY - 启动 Citation Linter 强校验");
            boolean verifySuccess = citationLinter.verify(response, graph);
            if (!verifySuccess) {
                log.warn("阶段 6 VERIFY 失败：大模型叙事存在虚假或缺失引用，强制本地降级，关联ID: {}", correlationId);
                return templateNarrative.fallback(graph, correlationId, "Citation linter verification failed");
            }

            // 回填元数据审计信息，并返回
            response.setNodes(rankedNodes);
            response.setModel(llmResponse.getModel());
            response.setTokensIn(llmResponse.getTokensIn());
            response.setTokensOut(llmResponse.getTokensOut());
            response.setLatencyMs(latencyMs);
            response.setCorrelationId(correlationId);

            log.info("Why-Engine 因果叙事构建顺利成功！总耗时 {}ms", latencyMs);
            return response;

        } catch (Exception e) {
            log.error("Why-Engine 执行期间发生未捕获的严重异常，强制本地优雅降级，关联ID: {}: {}",
                    correlationId, e.getMessage(), e);
            return templateNarrative.fallback(graph, correlationId, "Unexpected engine exception: " + e.getMessage());
        }
    }

    private String renderPrompt(MarketEvent trigger, List<EvidenceNode> rankedNodes) throws Exception {
        StringBuilder nodesBuilder = new StringBuilder();
        for (EvidenceNode node : rankedNodes) {
            nodesBuilder.append(String.format("- [%s] Type: %s, Relevance: %.2f, Payload: %s\n",
                    node.getNodeId(),
                    node.getNodeType().name(),
                    node.getRelevanceScore(),
                    node.getPayload()
            ));
        }

        return promptTemplate
                .replace("${EVENT_JSON}", objectMapper.writeValueAsString(trigger))
                .replace("${EVIDENCE_NODES}", nodesBuilder.toString());
    }

    private String loadPromptTemplate() {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("prompts/why_narrative.tmpl")) {
            if (is == null) {
                throw new IllegalStateException("缺失 prompt 模板文件：prompts/why_narrative.tmpl");
            }
            byte[] bytes = is.readAllBytes();
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("加载 Why-Engine Prompt 模板文件失败", e);
            throw new IllegalStateException("加载 Prompt 模板文件失败", e);
        }
    }

    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) {
                    hexString.append('0');
                }
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (Exception e) {
            return "sha256-fallback-" + System.currentTimeMillis();
        }
    }
}
