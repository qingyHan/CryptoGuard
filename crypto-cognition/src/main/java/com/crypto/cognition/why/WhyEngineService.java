package com.crypto.cognition.why;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.config.SidecarRequestFactory;
import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.EvidenceRanker;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * 认知层因果因由分析核心服务 (Why-Engine)。
 * <p>
 * 本服务实现了战略规划 § 5.2.2 规定的严密因果叙事生命周期：
 * 完全遵循“纯认知 Python 策略”，剥离了 Java 侧的 LlmGateway 直接推理依赖，
 * 所有 LLM 推理工作均外包至 Python 侧（FastAPI 微服务）。
 * 如果 Python 服务不可用或关闭，Java 侧立即触发纯本地模板的优雅降级保底，
 * 实现 100% 确定性的高可用性。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 * @deprecated since 3.0.0 — Why-Engine 主路径已迁移到 crypto-cognition-py
 * (Python sidecar)。降级由本类自己完成：{@link #analyze} 先经
 * {@link com.crypto.cognition.config.SidecarRequestFactory} 代理到 sidecar，
 * 请求失败或非 200 时才回落到本地模板叙事。**没有**外部路由器代为切换。
 * 新增 Why-Engine 能力不再在此类开发；迁移路径见 plandoc/ADR-002-python-sidecar.md。
 */
@Deprecated(since = "3.0.0")
@Slf4j
@Service
public class WhyEngineService {

    private final EvidenceGraphBuilder graphBuilder;
    private final EvidenceRanker ranker;
    private final TemplateNarrative templateNarrative;
    private final ObjectMapper objectMapper;
    private final CognitionProperties cognitionProperties;
    private final HttpClient httpClient;

    /**
     * 兼容原有测试与依赖注入的构造函数。
     */
    @Deprecated(since = "3.0.0")
    public WhyEngineService(
            EvidenceGraphBuilder graphBuilder,
            EvidenceRanker ranker,
            TemplateNarrative templateNarrative,
            ObjectMapper objectMapper) {
        this(graphBuilder, ranker, templateNarrative, objectMapper, new CognitionProperties());
    }

    /**
     * 包含 CognitionProperties 的完整构造函数。
     */
    @Autowired
    @Deprecated(since = "3.0.0")
    public WhyEngineService(
            EvidenceGraphBuilder graphBuilder,
            EvidenceRanker ranker,
            TemplateNarrative templateNarrative,
            ObjectMapper objectMapper,
            CognitionProperties cognitionProperties) {
        this.graphBuilder = graphBuilder;
        this.ranker = ranker;
        this.templateNarrative = templateNarrative;
        this.objectMapper = objectMapper;
        this.cognitionProperties = cognitionProperties;
        this.objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 专门用于单元测试的构造函数，支持注入 Mock HttpClient。
     */
    @Deprecated(since = "3.0.0")
    WhyEngineService(
            EvidenceGraphBuilder graphBuilder,
            EvidenceRanker ranker,
            TemplateNarrative templateNarrative,
            ObjectMapper objectMapper,
            CognitionProperties cognitionProperties,
            HttpClient httpClient) {
        this.graphBuilder = graphBuilder;
        this.ranker = ranker;
        this.templateNarrative = templateNarrative;
        this.objectMapper = objectMapper;
        this.cognitionProperties = cognitionProperties;
        this.httpClient = httpClient;
    }

    /**
     * 对突发的预警或信号事件执行完整的因果追因与叙事构建。
     *
     * @param trigger 触发本次认知链路的 MarketEvent 实体
     * @return 结构化的因果叙事分析结果（永不为 null；最坏情况下自动触发本地降级模板响应）
     */
    @Deprecated(since = "3.0.0")
    public WhyResponse analyze(MarketEvent trigger) {
        long startTime = System.currentTimeMillis();
        String correlationId = "why-" + trigger.getEventId();
        log.info("Why-Engine 开始追因分析: eventId={}, symbol={}, correlationId={}",
                trigger.getEventId(), trigger.getSymbol(), correlationId);

        EvidenceGraph graph = null;
        List<EvidenceNode> rankedNodes = java.util.Collections.emptyList();
        try {
            // 阶段 1：BUILD - 并并发构建证据图谱 (7路并行收集)
            graph = graphBuilder.buildFor(trigger);
            log.info("阶段 1 BUILD 完成：图谱节点数 {}, 边数 {}", graph.nodeCount(), graph.edgeCount());

            // 阶段 2：RANK - 对图谱节点降序排错，剔除相关度 < 0.1f 噪声节点
            rankedNodes = ranker.rank(graph, 12);
            log.info("阶段 2 RANK 完成：提取高价值相关因子数 {}", rankedNodes.size());

            // 阶段 3 & 4：代理调用 Python 微服务
            if (!cognitionProperties.isEnabled()) {
                log.info("Python 认知引擎已关闭，直接触发本地模板优雅降级，关联ID: {}", correlationId);
                return templateNarrative.fallback(graph, correlationId, "Python engine disabled by configuration");
            }

            String targetUrl = cognitionProperties.getPythonEngineUrl() + "/api/cognition/why/analyze";
            log.info("代理请求 Python FastAPI 端点: {}", targetUrl);

            WhyRequestDto requestDto = WhyRequestDto.builder()
                    .trigger(trigger)
                    .rankedNodes(rankedNodes)
                    .correlationId(correlationId)
                    .build();

            String jsonPayload = objectMapper.writeValueAsString(requestDto);

            HttpRequest request = SidecarRequestFactory.jsonPost(
                    targetUrl,
                    jsonPayload,
                    Duration.ofSeconds(30),
                    cognitionProperties.getPy().getInternalToken());

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                log.warn("Python 认知服务返回非 200 状态码: {}, 触发本地模板优雅降级, 关联ID: {}", response.statusCode(), correlationId);
                return templateNarrative.fallback(graph, correlationId, "Python response status: " + response.statusCode());
            }

            WhyResponse whyResponse = objectMapper.readValue(response.body(), WhyResponse.class);
            
            // 填充或修正元数据审计信息
            if (whyResponse.getNodes() == null || whyResponse.getNodes().isEmpty()) {
                whyResponse.setNodes(rankedNodes);
            }
            if (whyResponse.getCorrelationId() == null) {
                whyResponse.setCorrelationId(correlationId);
            }
            
            long latencyMs = System.currentTimeMillis() - startTime;
            whyResponse.setLatencyMs(latencyMs);

            log.info("Why-Engine 代理因果叙事构建顺利成功！总耗时 {}ms", latencyMs);
            return whyResponse;

        } catch (Exception e) {
            log.error("Why-Engine 执行期间发送请求至 Python 发生异常或服务不可用，触发本地模板优雅降级，关联ID: {}: {}",
                    correlationId, e.getMessage(), e);
            return templateNarrative.fallback(graph, correlationId, "Python connection or other exception: " + e.getMessage());
        }
    }

    /**
     * 用于序列化并发送至 Python 服务的 DTO 内部类。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class WhyRequestDto {
        private MarketEvent trigger;
        private List<EvidenceNode> rankedNodes;
        private String correlationId;
    }
}
