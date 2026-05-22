package com.crypto.cognition.cep;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmPurpose;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自然语言到 Flink CEP 规则 (JSON IR) 的智能编译器。
 * <p>
 * 通过少样本提示 (Few-Shot Prompting) 指导 LLM 将用户的投资或风控自然语言指令
 * 编译为高可读的 Flink CEP 规则 JSON 中间表达 (IR)。同时在代码层实施硬性安全护栏：
 * 滑动窗口的大小强行限制在 24 小时 (1440 分钟) 以内，防止 Flink State 状态爆炸与 OOM。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
public class CepRuleCompiler {

    private final LlmGateway llmGateway;
    private final ObjectMapper objectMapper;

    @Autowired
    public CepRuleCompiler(LlmGateway llmGateway, ObjectMapper objectMapper) {
        this.llmGateway = llmGateway;
        this.objectMapper = objectMapper;
    }

    /**
     * 将自然语言描述编译为标准 Flink CEP JSON IR 字符串。
     *
     * @param naturalLanguage 自然语言规则描述
     * @param defaultSymbol   默认分析交易对
     * @return 编译出的规范 JSON 串
     * @throws IllegalArgumentException 当检测到规则窗口违背安全护栏（> 24小时）时抛出
     */
    public String compile(String naturalLanguage, String defaultSymbol) {
        log.info("开始编译自然语言 Flink CEP 规则: naturalLanguage='{}', symbol={}", naturalLanguage, defaultSymbol);

        // 1. 定义 Few-shot prompts
        String systemPrompt = "你是一个高精密 Flink CEP (Complex Event Processing) 规则编译器。\n" +
                "你的唯一任务是把用户输入的关于数字资产行情、成交量、价格变动等自然语言描述，翻译成用于 Flink CEP 热注入的标准 JSON 中间表达 (JSON IR)。\n\n" +
                "### Flink CEP JSON IR 规范：\n" +
                "输出的 JSON 结构必须包含以下字段：\n" +
                "- `ruleName`: 规则中文描述简称\n" +
                "- `symbol`: 交易对标识（例如 \"BTCUSDT\"，若输入未提及，请使用注入的默认值）\n" +
                "- `windowSizeMinutes`: 复杂事件序列允许发生的最大滑动窗口时间（单位：分钟，必须为整数。例如：5分钟内、10分钟内，若未说明则默认为 10）\n" +
                "- `steps`: 触发链的有序步骤列表，每个步骤包含：\n" +
                "  - `patternName`: 状态机节点名称（如 \"first\", \"second\", \"current\" 等）\n" +
                "  - `conditionType`: 观测指标类型，可选值为: `PRICE_SPIKE`（暴涨）, `PRICE_DROP`（暴跌）, `VOLATILITY_ANOMALY`（振幅异常）, `VOLUME_ANOMALY`（放量异常）, `PRICE_ABOVE`（价格高于）, `PRICE_BELOW`（价格低于）\n" +
                "  - `operator`: 比较符，可选：`GREATER_THAN`, `LESS_THAN`, `GREATER_THAN_OR_EQUAL`, `LESS_THAN_OR_EQUAL`\n" +
                "  - `value`: 具体的判定阈值数值（如价格数值、或者是百分比 2.0% 或 3 倍）\n\n" +
                "### 示例 1：\n" +
                "输入: \"当 BTC 突破 60000 且 5分钟内成交量暴涨 3 倍以上时通知我\"\n" +
                "输出 JSON:\n" +
                "{\n" +
                "  \"ruleName\": \"BTC价格突破6万且5分钟放量突破\",\n" +
                "  \"symbol\": \"BTCUSDT\",\n" +
                "  \"windowSizeMinutes\": 5,\n" +
                "  \"steps\": [\n" +
                "    {\n" +
                "      \"patternName\": \"prev\",\n" +
                "      \"conditionType\": \"PRICE_ABOVE\",\n" +
                "      \"operator\": \"GREATER_THAN\",\n" +
                "      \"value\": \"60000\"\n" +
                "    },\n" +
                "    {\n" +
                "      \"patternName\": \"current\",\n" +
                "      \"conditionType\": \"VOLUME_ANOMALY\",\n" +
                "      \"operator\": \"GREATER_THAN_OR_EQUAL\",\n" +
                "      \"value\": \"3.0\"\n" +
                "    }\n" +
                "  ]\n" +
                "}\n\n" +
                "### 强约束约束条件：\n" +
                "1. 输出只能包含一个合法的单行或多行标准 JSON 字符串，严禁输出任何 markdown 解释或多余前缀！\n" +
                "2. 提取的 `windowSizeMinutes` 必须转换为纯数字（分钟单位）。\n" +
                "3. 解析出的 symbol 必须统一为大写。";

        String userMessage = String.format("默认交易对为: %s\n请将以下自然语言翻译为 Flink CEP JSON IR:\n\"%s\"", defaultSymbol, naturalLanguage);

        LlmRequest request = LlmRequest.builder()
                .purpose(LlmPurpose.AGENT_PLANNER)
                .systemPrompt(systemPrompt)
                .userMessage(userMessage)
                .budgetTokens(2000)
                .temperature(0.1)
                .build();

        LlmResponse response = llmGateway.complete(request);
        String rawJson = cleanJsonResponse(response.getContent());

        // 2. 解析 JSON 并执行强制性滑窗大小校验 (Guard)
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            int windowSizeMinutes = 10;
            if (root.has("windowSizeMinutes")) {
                windowSizeMinutes = root.get("windowSizeMinutes").asInt();
            }

            log.info("Flink CEP Rule 编译解析成功: ruleName={}, windowSizeMinutes={} 分钟",
                    root.has("ruleName") ? root.get("ruleName").asText() : "未知", windowSizeMinutes);

            if (windowSizeMinutes > 1440) {
                log.error("Flink CEP 规则编译被拦截: 滑动窗口为 {} 分钟, 超过硬限制 1440 分钟(24小时)!", windowSizeMinutes);
                throw new IllegalArgumentException("规则滑动窗口最大不得超过 24 小时，防止 Flink 集群状态爆炸");
            }

            return rawJson;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.error("解析编译出的 CEP JSON IR 发生异常. rawContent='{}'", rawJson, e);
            throw new RuntimeException("大模型编译 JSON IR 格式错乱，原因为: " + e.getMessage());
        }
    }

    /**
     * 清理 LLM 可能输出的 Markdown 代码块标记（如 ```json ... ```）。
     */
    private String cleanJsonResponse(String content) {
        if (content == null) return "{}";
        String cleaned = content.trim();
        if (cleaned.startsWith("```")) {
            // 去除 ```json 或 ```
            Pattern p = Pattern.compile("^```[a-zA-Z]*\\s*(.*?)\\s*```$", Pattern.DOTALL);
            Matcher m = p.matcher(cleaned);
            if (m.find()) {
                cleaned = m.group(1).trim();
            }
        }
        return cleaned;
    }
}
