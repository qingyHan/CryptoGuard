package com.crypto.cognition.agent.multiagent;

import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.config.CognitionProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 联邦协同编排主脑智能体 (CoordinatingAgent)。
 * <p>
 * 作为 Multi-Agent 联邦系统的协同主脑，在 Java + Python 混合架构下：
 * 正常流程（Happy Path）下，主脑整合用户的运行仓位、决策提问，并调用 RiskAgent 在 Java 侧完成高效的 pgvector 向量检索；
 * 随后向 Python 侧的无状态 FastAPI 联邦端点发起单次请求，由 Python 完成复杂的分析、风控和执行智能体并发会商和大模型最终融合决策。
 * 保底流程（Fallback Path）下，当 Python 微服务关闭或发生超时等异常时，主脑利用 Java 21 虚拟线程池并发调度本地的
 * AnalystAgent、RiskAgent 与 OperatorAgent，在 Java 侧完成确定性保底的 Markdown 会商报告组装，实现极其稳健的双重保障防御。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Component
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class CoordinatingAgent {

    private final AnalystAgent analystAgent;
    private final RiskAgent riskAgent;
    private final OperatorAgent operatorAgent;
    private final CognitionProperties cognitionProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public CoordinatingAgent(
            AnalystAgent analystAgent,
            RiskAgent riskAgent,
            OperatorAgent operatorAgent,
            CognitionProperties cognitionProperties,
            ObjectMapper objectMapper) {
        this.analystAgent = analystAgent;
        this.riskAgent = riskAgent;
        this.operatorAgent = operatorAgent;
        this.cognitionProperties = cognitionProperties;
        this.objectMapper = objectMapper;
        this.objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 用于单元测试的构造函数，允许注入 Mock 出来的 HttpClient。
     */
    CoordinatingAgent(
            AnalystAgent analystAgent,
            RiskAgent riskAgent,
            OperatorAgent operatorAgent,
            CognitionProperties cognitionProperties,
            ObjectMapper objectMapper,
            HttpClient httpClient) {
        this.analystAgent = analystAgent;
        this.riskAgent = riskAgent;
        this.operatorAgent = operatorAgent;
        this.cognitionProperties = cognitionProperties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /**
     * 启动多智能体联邦协同会商。
     *
     * @param userId        用户唯一标识
     * @param symbol        标的资产交易对，如 "BTC_USDT"
     * @param query         用户提问或核心意图指令
     * @param positionSize  当前网格运行的名义仓位本金 (USDT)
     * @return 联邦协同会商综合响应包
     */
    public FederatedAgentResponse federate(long userId, String symbol, String query, double positionSize) {
        log.info("CoordinatingAgent 启动多智能体联邦协同会商: userId={}, symbol={}, query={}, positionSize={}",
                userId, symbol, query, positionSize);

        if (!cognitionProperties.isEnabled()) {
            log.info("Python 联邦协同服务关闭，强制触发 Java 本地保底协同");
            return executeJavaFallback(userId, symbol, query, positionSize);
        }

        try {
            // 1. 调用 RiskAgent 执行 pgvector 历史相似案例召回与基础指标计算，组装数据
            RiskAgent.RiskResponse riskRes = riskAgent.analyzeRisk(userId, symbol, positionSize);

            String targetUrl = cognitionProperties.getPythonEngineUrl() + "/api/v1/cognition/agent/federate";
            log.info("向 Python 联邦协同引擎发起请求: {}", targetUrl);

            FederatedAgentRequestDto requestDto = FederatedAgentRequestDto.builder()
                    .userId(userId)
                    .symbol(symbol)
                    .query(query)
                    .positionSize(positionSize)
                    .similarCases(riskRes.getSimilarCases())
                    .build();

            String jsonPayload = objectMapper.writeValueAsString(requestDto);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                FederatedAgentResponse federatedResponse = objectMapper.readValue(response.body(), FederatedAgentResponse.class);
                log.info("Python FastAPI 联邦协同会商成功");
                return federatedResponse;
            } else {
                log.warn("Python 联邦协同服务返回异常状态码: {}, 触发 Java 侧自愈保底降级", response.statusCode());
                return executeJavaFallback(userId, symbol, query, positionSize);
            }
        } catch (Exception e) {
            log.error("请求 Python FastAPI 联邦会商异常: {}, 触发 Java 侧自愈保底降级", e.getMessage(), e);
            return executeJavaFallback(userId, symbol, query, positionSize);
        }
    }

    /**
     * Java 侧本地保底防御机制：多智能体并发计算与确定性 Markdown 拼接。
     */
    private FederatedAgentResponse executeJavaFallback(long userId, String symbol, String query, double positionSize) {
        log.info("启动 Java 侧本地保底防御协同机制");
        AnalystAgent.AnalystResponse analystRes;
        RiskAgent.RiskResponse riskRes;

        // 1. 利用 Java 21 虚拟线程池并发调度 Analyst 与 Risk 智能体（Java 本地确定性运行）
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CompletableFuture<AnalystAgent.AnalystResponse> analystFuture = CompletableFuture.supplyAsync(
                    () -> analystAgent.analyze(symbol, query), executor);
            CompletableFuture<RiskAgent.RiskResponse> riskFuture = CompletableFuture.supplyAsync(
                    () -> riskAgent.analyzeRisk(userId, symbol, positionSize), executor);

            // 等待并发任务结束
            CompletableFuture.allOf(analystFuture, riskFuture).join();

            analystRes = analystFuture.get();
            riskRes = riskFuture.get();
        } catch (Exception e) {
            log.error("本地保底协同并发调度子智能体遭遇异常: {}", e.getMessage(), e);
            analystRes = AnalystAgent.AnalystResponse.builder()
                    .analysisMarkdown("### ⚠️ 分析降级\n并发调度遭遇异常，无法提取实时因果图谱。")
                    .marketTrend("SIDEWAYS")
                    .confidence(0.50)
                    .build();
            riskRes = RiskAgent.RiskResponse.builder()
                    .currentExposure(positionSize * 0.05)
                    .valueAtRisk5Pct(-0.05)
                    .maxHistoricalDrawdown(0.10)
                    .riskVerdict("MEDIUM")
                    .riskAnalysisMarkdown("### ⚠️ 风控评估降级\n并发调度异常，使用基础安全阈值设定。")
                    .build();
        }

        // 2. 根据风控评估，串行调度 Operator 产生安全操作指令及数字签名
        OperatorAgent.OperatorResponse operatorRes = operatorAgent.analyzeAction(
                userId, symbol, riskRes.getRiskVerdict(), riskRes.getMaxHistoricalDrawdown());

        // 3. 进行确定性降级拼接 Markdown 叙事
        String consolidatedMarkdown = String.format(
                "# ⚠️ 联邦决策协调会商报告 (集成降级)\n\n" +
                "由于大模型聚合服务繁忙，以下为子智能体原始会商数据拼装：\n\n" +
                "## 📈 市场趋势分析 (Analyst)\n" +
                "- 趋势判定: **%s** (置信度: %.2f%%)\n\n" +
                "## 🛡️ 尾部风险暴露诊断 (Risk)\n" +
                "- 风险评级: **%s**\n" +
                "- 5%% 极值 VaR 暴露比例: %.2f%%\n" +
                "- 历史最大回撤: %.2f%%\n\n" +
                "## ⚙️ 防御性执行建议 (Operator)\n" +
                "- 推荐动作: `%s`\n" +
                "- **二次确认哈希**: `%s`\n\n" +
                "**[联邦冲突消解建议]**：市场趋势虽偏置为 `%s`，但由于极端波动已侵蚀风控防线，建议严格按照操作智能体建议的 `%s` 进行安全对冲，以保护本金安全。",
                analystRes.getMarketTrend(), analystRes.getConfidence() * 100.0,
                riskRes.getRiskVerdict(), riskRes.getValueAtRisk5Pct() * 100.0, riskRes.getMaxHistoricalDrawdown() * 100.0,
                operatorRes.getActionType(), operatorRes.getSignature(),
                analystRes.getMarketTrend(), operatorRes.getActionType()
        );

        return FederatedAgentResponse.builder()
                .symbol(symbol)
                .marketTrend(analystRes.getMarketTrend())
                .confidence(analystRes.getConfidence())
                .currentExposure(riskRes.getCurrentExposure())
                .valueAtRisk5Pct(riskRes.getValueAtRisk5Pct())
                .maxHistoricalDrawdown(riskRes.getMaxHistoricalDrawdown())
                .riskVerdict(riskRes.getRiskVerdict())
                .actionType(operatorRes.getActionType())
                .signature(operatorRes.getSignature())
                .timestamp(operatorRes.getTimestamp())
                .consolidatedAnalysisMarkdown(consolidatedMarkdown)
                .build();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FederatedAgentResponse {
        private String symbol;
        private String marketTrend;
        private double confidence;
        private double currentExposure;
        private double valueAtRisk5Pct;
        private double maxHistoricalDrawdown;
        private String riskVerdict;
        private String actionType;
        private String signature;
        private long timestamp;
        private String consolidatedAnalysisMarkdown;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FederatedAgentRequestDto {
        @com.fasterxml.jackson.annotation.JsonProperty("userId")
        private long userId;
        @com.fasterxml.jackson.annotation.JsonProperty("symbol")
        private String symbol;
        @com.fasterxml.jackson.annotation.JsonProperty("query")
        private String query;
        @com.fasterxml.jackson.annotation.JsonProperty("positionSize")
        private double positionSize;
        @com.fasterxml.jackson.annotation.JsonProperty("similarCases")
        private List<CaseRecord> similarCases;
    }
}
