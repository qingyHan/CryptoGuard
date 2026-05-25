package com.crypto.cognition.agent.orchestrator;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.ChatMessage;
import com.crypto.cognition.agent.model.ChatStep;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.agent.tool.Tool;
import com.crypto.cognition.agent.tool.ToolRegistry;
import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.why.TemplateNarrative;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReAct (Thought-Action-Observation) 智能体核心推理调度引擎。
 * <p>
 * 完全遵循“纯认知 Python 策略”，剥离了 Java 侧的 LlmGateway 直接推理依赖，
 * 所有 LLM 推理工作均代理请求 Python 侧（FastAPI 微服务）。
 * 封装多轮 ReAct 循环推理机制，并带有最大 8 步硬拦截防护、Token 预算熔断控制，
 * 遇到严重解析错误或断流熔断时，平滑降级至本地 TemplateNarrative 输出。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class AgentOrchestrator {

    private final ToolRegistry toolRegistry;
    private final TemplateNarrative templateNarrative;
    private final EvidenceGraphBuilder evidenceGraphBuilder;
    private final ObjectMapper objectMapper;
    private final CognitionProperties cognitionProperties;
    private final HttpClient httpClient;

    /**
     * @deprecated 请使用 {@link #AgentOrchestrator(ToolRegistry, TemplateNarrative, EvidenceGraphBuilder, ObjectMapper, CognitionProperties)}
     */
    @Deprecated
    public AgentOrchestrator(
            LlmGateway llmGateway,
            ToolRegistry toolRegistry,
            TemplateNarrative templateNarrative,
            EvidenceGraphBuilder evidenceGraphBuilder,
            ObjectMapper objectMapper) {
        this(toolRegistry, templateNarrative, evidenceGraphBuilder, objectMapper, new CognitionProperties());
    }

    /**
     * 完整构造函数。
     */
    @Autowired
    public AgentOrchestrator(
            ToolRegistry toolRegistry,
            TemplateNarrative templateNarrative,
            EvidenceGraphBuilder evidenceGraphBuilder,
            ObjectMapper objectMapper,
            CognitionProperties cognitionProperties) {
        this.toolRegistry = toolRegistry;
        this.templateNarrative = templateNarrative;
        this.evidenceGraphBuilder = evidenceGraphBuilder;
        this.objectMapper = objectMapper;
        this.cognitionProperties = cognitionProperties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 运行 ReAct 推理大脑循环，生成终局决策消息。
     *
     * @param symbol      分析的标的交易对
     * @param query       当前用户提出的问题
     * @param chatHistory 历史消息序列 (上下文)
     * @param ctx         智能体 Session 护栏上下文
     * @return 完美的智能体回复 ChatMessage 实体
     */
    public ChatMessage runReActLoop(String symbol, String query, List<ChatMessage> chatHistory, AgentContext ctx) {
        log.info("AgentOrchestrator 启动 ReAct 推理引擎: symbol={}, query={}, correlationId={}",
                symbol, query, ctx.getCorrelationId());

        // 1. 构建工具声明段
        StringBuilder toolDesc = new StringBuilder();
        for (Tool tool : toolRegistry.getRegistry().values()) {
            toolDesc.append(String.format("- 工具名称: %s\n", tool.name()));
            toolDesc.append(String.format("  功能描述: %s\n", tool.description()));
            toolDesc.append(String.format("  输入Schema: %s\n\n", tool.inputSchema().toString()));
        }

        // 2. 编写严格的 ReAct System Prompt 规约
        String systemPrompt = "你是一个数字资产量化风控套利决策智能体 (Agent)。你的任务是通过与各种微型数据工具交互，分析当前市场异动、盘口深度、大单成交、巨鲸流向和算法模型状态，并给出一个终局的投资风控建议。\n\n" +
                "你能够调用以下定义的所有微工具事实源：\n\n" +
                toolDesc + "\n" +
                "### 推理规约 (ReAct 思考-行动循环)\n" +
                "你必须采用 Thought -> Action -> Observation 的交替循环进行多步推理。你每次只能产生一个思考 Thought 和一个行动 Action。不要自己模拟 Observation 结果！\n" +
                "你的输出必须严格遵循以下三种格式之一，不得产生任何 markdown 包裹以外的多余段落：\n\n" +
                "格式 A (调用微工具进行市场事实搜集)：\n" +
                "Thought: [陈述你当前的深入思考与逻辑推理，描述你想通过工具获取什么]\n" +
                "Action: tool_name({\"key\": \"value\"})\n\n" +
                "格式 B (已掌握充足事实并决定退出推理)：\n" +
                "Thought: [陈述你目前已掌握所有必要事实并得出终局推导结论]\n" +
                "Action: final_answer({\"action\": \"BUY\"|\"SELL\"|\"HOLD\", \"confidence\": 0.95, \"rationale\": \"决策原因分析陈述...\", \"view_spec_json\": \"...\"})\n\n" +
                "### 强约束条件：\n" +
                "1. 你必须使用简体中文编写 Thought 和 rationale。\n" +
                "2. Action 行后的括号中必须是一个合法的单行 JSON 字符串，且必须完美符合该工具的 inputSchema，严禁编造参数！\n" +
                "3. 你的终局答复中，view_spec_json 必须是一个包含可视化 DSL 看板的转义后的 JSON 字符串。如果没有可视化图表需求，必须输出空 JSON 字符串 \"{}\"。";

        // 3. 构建用户消息 (集成历史上下文)
        StringBuilder userMsgBuilder = new StringBuilder();
        if (chatHistory != null && !chatHistory.isEmpty()) {
            userMsgBuilder.append("### 历史多轮对话上下文：\n");
            for (ChatMessage msg : chatHistory) {
                userMsgBuilder.append(String.format("[%s]: %s\n", msg.getSender(), msg.getContent()));
                if (msg.getViewSpec() != null && !msg.getViewSpec().isBlank() && !"{}".equals(msg.getViewSpec())) {
                    userMsgBuilder.append(String.format("[附带看板 Spec]: %s\n", msg.getViewSpec()));
                }
            }
            userMsgBuilder.append("\n");
        }
        userMsgBuilder.append(String.format("### 针对交易对 %s，当前用户提问：\n%s\n", symbol, query));
        String userMessage = userMsgBuilder.toString();

        List<ChatStep> steps = new ArrayList<>();
        int currentStep = 1;
        boolean finished = false;
        String finalContent = "";
        String finalViewSpec = "{}";
        String nextPromptInput = userMessage;

        // 4. 开始交替推理循环
        while (currentStep <= ctx.getMaxSteps() && !finished) {
            log.info("执行 ReAct 推理步骤: {}/{}", currentStep, ctx.getMaxSteps());

            LlmRequestDto requestDto = LlmRequestDto.builder()
                    .purpose("AGENT_PLANNER")
                    .systemPrompt(systemPrompt)
                    .userMessage(nextPromptInput)
                    .budgetTokens(ctx.getTokenBudget() > 0 ? ctx.getTokenBudget() : 30000)
                    .temperature(0.1)
                    .correlationId(ctx.getCorrelationId())
                    .build();

            long stepStart = System.currentTimeMillis();
            LlmResponseDto llmResponse = null;
            try {
                if (!cognitionProperties.isEnabled()) {
                    log.warn("Python 认知服务未启用，触发本地降级！");
                    return runTemplateFallback(symbol, ctx.getCorrelationId(), "Python engine disabled by configuration");
                }

                String targetUrl = cognitionProperties.getPythonEngineUrl() + "/api/v1/cognition/llm/complete";
                String jsonPayload = objectMapper.writeValueAsString(requestDto);

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(targetUrl))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(45))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 200) {
                    llmResponse = objectMapper.readValue(response.body(), LlmResponseDto.class);
                } else {
                    log.error("Python LLM 接口返回非 200 状态码: {}, 触发本地降级！", response.statusCode());
                    return runTemplateFallback(symbol, ctx.getCorrelationId(), "Python response status: " + response.statusCode());
                }
            } catch (Exception e) {
                log.error("LLM 接口调用在 ReAct 循环中抛出异常，强制启动本地降级！", e);
                return runTemplateFallback(symbol, ctx.getCorrelationId(), "LLM gateway exception: " + e.getMessage());
            }

            String rawContent = llmResponse.getContent();
            long stepDuration = System.currentTimeMillis() - stepStart;

            // 如果网关整体返回了降级标志，则平滑滑入本地降级
            if (llmResponse.isFallbackUsed() && "local_template_fallback".equals(llmResponse.getModel())) {
                log.warn("检测到 LLM 网关已滑入 Local Template Fallback，启动本地降级！");
                return runTemplateFallback(symbol, ctx.getCorrelationId(), "LLM Gateway fallbacked to local template");
            }

            // 解析 Thought & Action 名称 & Action 参数
            String thought = parseThought(rawContent);
            String actionName = parseActionName(rawContent);
            String actionInputStr = parseActionInput(rawContent);

            if (actionName == null) {
                String errorMsg = "格式错误：大模型输出没有匹配到正确的 Action: tool_name({...}) 语法。";
                log.warn(errorMsg);
                
                nextPromptInput = nextPromptInput + "\n" +
                        "Thought: " + (thought != null ? thought : rawContent) + "\n" +
                        "Observation: [格式纠正] 请严格使用 `Action: tool_name({\"param1\": \"val1\"})` 的格式输出，严禁带有多余括号或未闭合 JSON。";

                steps.add(ChatStep.builder()
                        .stepNumber(currentStep)
                        .thought(thought != null ? thought : rawContent)
                        .action("error_format")
                        .actionInput("{}")
                        .observation(errorMsg)
                        .durationMs(stepDuration)
                        .build());

                currentStep++;
                continue;
            }

            // 校验 Action JSON 入参
            JsonNode actionInputNode;
            try {
                actionInputNode = objectMapper.readTree(actionInputStr);
            } catch (Exception e) {
                String errorMsg = "参数解析失败: 捕获到非闭合或畸形的 JSON 字符串: " + e.getMessage();
                log.warn("工具 [{}] 参数解析异常: {}", actionName, actionInputStr);

                nextPromptInput = nextPromptInput + "\n" +
                        "Thought: " + thought + "\n" +
                        "Action: " + actionName + "(" + actionInputStr + ")\n" +
                        "Observation: [格式纠正] 你的 Action JSON 解析失败。请保证传递的参数是一个合法的标准单行 JSON，如：{\"symbol\":\"BTCUSDT\"}";

                steps.add(ChatStep.builder()
                        .stepNumber(currentStep)
                        .thought(thought)
                        .action(actionName)
                        .actionInput(actionInputStr)
                        .observation(errorMsg)
                        .durationMs(stepDuration)
                        .build());

                currentStep++;
                continue;
            }

            // 执行工具调用
            long toolStart = System.currentTimeMillis();
            Observation observation = toolRegistry.invoke(actionName, actionInputNode, ctx);
            long toolDuration = System.currentTimeMillis() - toolStart;

            String obsDataStr;
            if (observation.isSuccess()) {
                obsDataStr = observation.getData().toString();
            } else {
                obsDataStr = "[调用失败] " + observation.getError();
            }

            steps.add(ChatStep.builder()
                    .stepNumber(currentStep)
                    .thought(thought)
                    .action(actionName)
                    .actionInput(actionInputStr)
                    .observation(obsDataStr)
                    .durationMs(stepDuration + toolDuration)
                    .build());

            // 若命中 final_answer，则成功终局优雅退出
            if ("final_answer".equals(actionName)) {
                finished = true;
                if (observation.isSuccess()) {
                    JsonNode data = observation.getData();
                    finalContent = data.has("rationale") ? data.get("rationale").asText() : "";
                    finalViewSpec = data.has("view_spec_json") ? data.get("view_spec_json").asText() : "{}";
                    
                    String recAction = data.has("action") ? data.get("action").asText() : "HOLD";
                    double confidence = data.has("confidence") ? data.get("confidence").asDouble() : 0.0;
                    
                    finalContent = String.format("### 🧠 决策大脑最终风控判定: **%s** (置信度: %.1f%%)\n\n%s",
                            recAction, confidence * 100, finalContent);
                } else {
                    finalContent = "风控决策异常结束: " + observation.getError();
                }
                break;
            }

            // 拼装下一轮 ReAct 的观察面
            nextPromptInput = nextPromptInput + "\n" +
                    "Thought: " + thought + "\n" +
                    "Action: " + actionName + "(" + actionInputStr + ")\n" +
                    "Observation: " + obsDataStr;

            currentStep++;
        }

        // 5. 若未正常终局（如超越最大步数 8 步限制，死循环断流保护），触发降级
        if (!finished) {
            log.warn("ReAct 推理循环已超越 {} 步硬上限，触发死循环断流降级防护！", ctx.getMaxSteps());
            return runTemplateFallback(symbol, ctx.getCorrelationId(), "ReAct loop limit exceeded max_steps limit: " + ctx.getMaxSteps());
        }

        // 6. 返回正常智能体回复消息
        return ChatMessage.builder()
                .messageId(UUID.randomUUID().toString())
                .sessionId(ctx.getCorrelationId())
                .sender("agent")
                .content(finalContent)
                .viewSpec(finalViewSpec)
                .steps(steps)
                .createdAt(LocalDateTime.now())
                .build();
    }

    /**
     * 调用本地模板降级引擎，输出完美的 100% 格式合规的回退消息。
     */
    private ChatMessage runTemplateFallback(String symbol, String correlationId, String reason) {
        log.warn("正在执行本地降级策略进行多轮对话回复...");
        try {
            // 构造一个虚拟 MarketEvent 传入 TemplateNarrative
            MarketEvent trigger = MarketEvent.builder()
                    .eventId(correlationId)
                    .eventType("AGENT_FALLBACK")
                    .symbol(symbol)
                    .triggerTime(LocalDateTime.now())
                    .message("智能决策大脑平滑熔断，系统本地降级回复。")
                    .payloadJson("{}")
                    .build();

            // 调用 EvidenceGraphBuilder 并发构建图谱
            EvidenceGraph graph = evidenceGraphBuilder.buildFor(trigger);
            WhyResponse whyResponse = templateNarrative.fallback(graph, correlationId, reason);

            String formattedContent = "### 🛡️ 系统安全护栏降级提示\n" +
                    "当前决策大脑分析任务因 **`" + reason + "`** 触发系统 Token 熔断或死循环断流保护。\n" +
                    "我们已平滑启动本地高价值降级叙事模板，为您提供绝对事实安全的决策快照：\n\n" +
                    whyResponse.getSummary();

            return ChatMessage.builder()
                    .messageId(UUID.randomUUID().toString())
                    .sessionId(correlationId)
                    .sender("agent")
                    .content(formattedContent)
                    .viewSpec("{}")
                    .steps(new ArrayList<>())
                    .createdAt(LocalDateTime.now())
                    .build();
        } catch (Exception e) {
            log.error("本地降级生成失败: {}", e.getMessage(), e);
            return ChatMessage.builder()
                    .messageId(UUID.randomUUID().toString())
                    .sessionId(correlationId)
                    .sender("agent")
                    .content("### 🚨 紧急系统降级提示\n当前系统检测到决策引擎死循环断流，并且图谱服务异常，无法自动构建决策摘要，请联系系统管理员排查。")
                    .viewSpec("{}")
                    .steps(new ArrayList<>())
                    .createdAt(LocalDateTime.now())
                    .build();
        }
    }

    /**
     * 正则解析大模型输出中的 Thought 行内容。
     */
    private String parseThought(String text) {
        if (text == null) return null;
        Pattern p = Pattern.compile("Thought:\\s*(.*?)(?=\\s*Action:|$)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher m = p.matcher(text);
        if (m.find()) {
            return m.group(1).trim();
        }
        return null;
    }

    /**
     * 正则解析大模型输出中的 Action 工具名称。
     */
    private String parseActionName(String text) {
        if (text == null) return null;
        Pattern p = Pattern.compile("Action:\\s*([a-zA-Z_0-9]+)", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(text);
        if (m.find()) {
            return m.group(1).trim();
        }
        return null;
    }

    /**
     * 极其鲁棒的参数 JSON 捕获逻辑：查找 "Action:" 后方的第一个 '{' 与最后一个 '}'，闭合输出。
     */
    private String parseActionInput(String text) {
        if (text == null) return null;
        int actionIdx = text.toLowerCase().indexOf("action:");
        if (actionIdx == -1) {
            
            return null;
        }
        int startJson = text.indexOf("{", actionIdx);
        if (startJson == -1) {
            return null;
        }
        int endJson = text.lastIndexOf("}");
        if (endJson == -1 || endJson < startJson) {
            return null;
        }
        return text.substring(startJson, endJson + 1).trim();
    }

    @lombok.Data
    @lombok.Builder
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class LlmRequestDto {
        private String purpose;
        private String systemPrompt;
        private String userMessage;
        private int budgetTokens;
        private double temperature;
        private String cacheKey;
        private String fallbackStrategy;
        private String correlationId;
    }

    @lombok.Data
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class LlmResponseDto {
        private String content;
        private String model;
        private int tokensIn;
        private int tokensOut;
        private int latencyMs;
        private String correlationId;
        private boolean fromCache;
        private boolean fallbackUsed;
    }
}
