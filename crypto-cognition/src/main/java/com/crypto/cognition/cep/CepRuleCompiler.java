package com.crypto.cognition.cep;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.llm.LlmGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自然语言到 Flink CEP 规则 (JSON IR) 的智能编译器。
 * <p>
 * 现已升级为 Java + Python 双引擎混合计算架构。Java 作为事务和控制防线，
 * 负责代理请求 Python FastAPI 高性能 AI 端点执行自然语言到 CEP 规则的智能编译。
 * 同时，Java 端保留 24 小时滑动安全窗口校验作为硬性防护栏，防止 Flink State 状态爆炸与 OOM。
 * 若 Python AI 服务离线或出错，Java 侧将优雅降级到 100% 确定性的本地正则解析算法。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class CepRuleCompiler {

    private final ObjectMapper objectMapper;
    private final CognitionProperties cognitionProperties;
    private final HttpClient httpClient;

    /**
     * @deprecated 请使用 {@link #CepRuleCompiler(ObjectMapper)}
     */
    @Deprecated(since = "3.0.0")
    public CepRuleCompiler(LlmGateway llmGateway, ObjectMapper objectMapper) {
        this(objectMapper, new CognitionProperties());
    }

    /**
     * @deprecated 请使用 {@link #CepRuleCompiler(ObjectMapper, CognitionProperties)}
     */
    @Deprecated(since = "3.0.0")
    public CepRuleCompiler(LlmGateway llmGateway, ObjectMapper objectMapper, CognitionProperties cognitionProperties) {
        this(objectMapper, cognitionProperties);
    }

    /**
     * 兼容原有注入的 1 参数构造函数。
     */
    @Deprecated(since = "3.0.0")
    public CepRuleCompiler(ObjectMapper objectMapper) {
        this(objectMapper, new CognitionProperties());
    }

    /**
     * 支持 CognitionProperties 注入的 2 参数全装构造函数。
     */
    @Autowired
    @Deprecated(since = "3.0.0")
    public CepRuleCompiler(ObjectMapper objectMapper, CognitionProperties cognitionProperties) {
        this.objectMapper = objectMapper;
        this.cognitionProperties = cognitionProperties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 将自然语言描述编译为标准 Flink CEP JSON IR 字符串。
     *
     * @param naturalLanguage 自然语言规则描述
     * @param defaultSymbol   默认分析交易对
     * @return 编译出的规范 JSON 串
     * @throws IllegalArgumentException 当检测到规则窗口违背安全护栏（> 24小时）时抛出
     */
    @Deprecated(since = "3.0.0")
    public String compile(String naturalLanguage, String defaultSymbol) {
        log.info("开始编译自然语言 Flink CEP 规则: naturalLanguage='{}', symbol={}", naturalLanguage, defaultSymbol);

        String rawJson = null;
        if (cognitionProperties.isEnabled()) {
            try {
                String targetUrl = cognitionProperties.getPythonEngineUrl() + "/api/cognition/cep/compile";
                log.info("代理请求 Python FastAPI CEP 编译端点: {}", targetUrl);

                CepCompileRequestDto requestDto = CepCompileRequestDto.builder()
                        .naturalLanguage(naturalLanguage)
                        .defaultSymbol(defaultSymbol)
                        .build();

                String jsonPayload = objectMapper.writeValueAsString(requestDto);

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(targetUrl))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 200) {
                    CepCompileResponseDto responseDto = objectMapper.readValue(response.body(), CepCompileResponseDto.class);
                    rawJson = responseDto.getCompiledRuleJson();
                    log.info("Python FastAPI CEP 编译成功");
                } else {
                    log.warn("Python CEP 编译端点返回状态码 {}, 将降级到本地正则解析", response.statusCode());
                }
            } catch (Exception e) {
                log.warn("通过 Python FastAPI 编译 CEP 规则失败: {}, 将优雅降级到本地正则解析", e.getMessage());
            }
        }

        if (rawJson == null) {
            log.info("触发本地正则引擎确定性降级编译...");
            rawJson = compileWithLocalRegex(naturalLanguage, defaultSymbol);
        }

        // 2. 解析 JSON 并执行强制性滑窗大小校验 (Guard)
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            int windowSizeMinutes = 10;
            if (root.has("windowSizeMinutes")) {
                windowSizeMinutes = root.get("windowSizeMinutes").asInt();
            } else if (root.has("window_size_minutes")) {
                windowSizeMinutes = root.get("window_size_minutes").asInt();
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
     * 基于精密本地正则和中文关键字的高效 Flink CEP 编译器（100% 确定性保底逻辑）。
     */
    private String compileWithLocalRegex(String naturalLanguage, String defaultSymbol) {
        try {
            // 1. 滑动窗口提取 ((\\d+)\\s*(分钟|小时|天))
            int windowSizeMinutes = 10;
            Pattern windowPattern = Pattern.compile("(\\d+)\\s*(分钟|小时|天)");
            Matcher windowMatcher = windowPattern.matcher(naturalLanguage);
            if (windowMatcher.find()) {
                int num = Integer.parseInt(windowMatcher.group(1));
                String unit = windowMatcher.group(2);
                if ("分钟".equals(unit)) {
                    windowSizeMinutes = num;
                } else if ("小时".equals(unit)) {
                    windowSizeMinutes = num * 60;
                } else if ("天".equals(unit)) {
                    windowSizeMinutes = num * 1440;
                }
            }

            // 2. 交易对 symbol 提取
            String symbol = defaultSymbol;
            Pattern symbolPattern = Pattern.compile("([A-Za-z]+)", Pattern.CASE_INSENSITIVE);
            Matcher symbolMatcher = symbolPattern.matcher(naturalLanguage);
            while (symbolMatcher.find()) {
                String word = symbolMatcher.group(1).toUpperCase();
                if (word.equals("BTC") || word.equals("ETH") || word.equals("SOL") || word.equals("BNB") || word.equals("XRP") || word.equals("DOGE") || word.equals("ADA")) {
                    symbol = word + "USDT";
                    break;
                } else if (word.endsWith("USDT") || word.endsWith("BTC") || word.endsWith("ETH")) {
                    symbol = word;
                    break;
                }
            }

            // 3. 构建 JSON IR 树
            ObjectNode rootNode = objectMapper.createObjectNode();
            rootNode.put("ruleName", "本地正则规则引擎编译: " + naturalLanguage);
            rootNode.put("symbol", symbol);
            rootNode.put("windowSizeMinutes", windowSizeMinutes);

            ArrayNode stepsNode = objectMapper.createArrayNode();
            String[] clauses = naturalLanguage.split("且|并|,|，|and");
            Pattern numPattern = Pattern.compile("(\\d+(?:\\.\\d+)?)");
            String[] patternNames = {"prev", "current"};
            int stepIndex = 0;

            for (String clause : clauses) {
                // 排除纯时间段描述，防止其被误判为阈值
                if ((clause.contains("分钟") || clause.contains("小时") || clause.contains("天")) 
                        && !clause.contains("放量") && !clause.contains("突破") && !clause.contains("高于") 
                        && !clause.contains("低于") && !clause.contains("暴跌") && !clause.contains("暴涨")) {
                    continue;
                }

                String conditionType = null;
                String operator = null;
                String value = null;

                if (clause.contains("成交量") || clause.contains("放量") || clause.contains("倍")) {
                    conditionType = "VOLUME_ANOMALY";
                    operator = "GREATER_THAN_OR_EQUAL";
                    Pattern volNumPattern = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*倍?");
                    Matcher m = volNumPattern.matcher(clause);
                    if (m.find()) {
                        value = m.group(1);
                    } else {
                        value = "2.0";
                    }
                } else if (clause.contains("低于")) {
                    conditionType = "PRICE_BELOW";
                    operator = "LESS_THAN";
                    Matcher m = numPattern.matcher(clause);
                    if (m.find()) {
                        value = m.group(1);
                    }
                } else if (clause.contains("高于") || clause.contains("突破")) {
                    conditionType = "PRICE_ABOVE";
                    operator = "GREATER_THAN";
                    Matcher m = numPattern.matcher(clause);
                    if (m.find()) {
                        value = m.group(1);
                    }
                } else if (clause.contains("暴跌") || clause.contains("下跌")) {
                    conditionType = "PRICE_DROP";
                    operator = "LESS_THAN";
                    Matcher m = numPattern.matcher(clause);
                    if (m.find()) {
                        value = m.group(1);
                    }
                } else if (clause.contains("暴涨") || clause.contains("上涨")) {
                    conditionType = "PRICE_SPIKE";
                    operator = "GREATER_THAN";
                    Matcher m = numPattern.matcher(clause);
                    if (m.find()) {
                        value = m.group(1);
                    }
                }

                if (conditionType != null && value != null) {
                    ObjectNode stepNode = objectMapper.createObjectNode();
                    stepNode.put("patternName", patternNames[Math.min(stepIndex++, patternNames.length - 1)]);
                    stepNode.put("conditionType", conditionType);
                    stepNode.put("operator", operator);
                    stepNode.put("value", value);
                    stepsNode.add(stepNode);
                }
            }

            // 保底步骤，防止空 steps
            if (stepsNode.isEmpty()) {
                ObjectNode stepNode = objectMapper.createObjectNode();
                stepNode.put("patternName", "prev");
                stepNode.put("conditionType", "PRICE_SPIKE");
                stepNode.put("operator", "GREATER_THAN");
                stepNode.put("value", "2.0");
                stepsNode.add(stepNode);
            }

            rootNode.set("steps", stepsNode);
            return objectMapper.writeValueAsString(rootNode);

        } catch (Exception e) {
            log.error("本地正则编译 Flink CEP 规则发生严重异常: {}", e.getMessage(), e);
            return "{\"ruleName\":\"Fallback\",\"symbol\":\"" + defaultSymbol + "\",\"windowSizeMinutes\":10,\"steps\":[{\"patternName\":\"prev\",\"conditionType\":\"PRICE_SPIKE\",\"operator\":\"GREATER_THAN\",\"value\":\"2.0\"}]}";
        }
    }

    /**
     * CEP 编译请求 DTO。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class CepCompileRequestDto {
        private String naturalLanguage;
        private String defaultSymbol;
    }

    /**
     * CEP 编译响应 DTO。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Deprecated(since = "3.0.0")
    public static class CepCompileResponseDto {
        private String compiledRuleJson;
    }
}
