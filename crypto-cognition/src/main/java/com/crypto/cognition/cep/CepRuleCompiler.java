package com.crypto.cognition.cep;

import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自然语言到 Flink CEP 规则 (JSON IR) 的智能编译器。
 * <p>
 * Python Sidecar 是自然语言编译主路径；Java 保留 24 小时窗口校验，防止 Flink State 无界增长。
 * Sidecar 不可用时使用受限的本地正则解析器，不在 Java 中调用 LLM。
 * </p>
 *
 */
@Slf4j
@Service
public class CepRuleCompiler {

    private final ObjectMapper objectMapper;
    private final CognitionSidecarGateway sidecarGateway;
    private final CognitionSidecarOutcomeRecorder outcomeRecorder;

    /**
     * 装配 JSON 护栏和 Python Sidecar 出站端口。
     */
    @Autowired
    public CepRuleCompiler(
            ObjectMapper objectMapper,
            CognitionSidecarGateway sidecarGateway,
            CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this.objectMapper = objectMapper;
        this.sidecarGateway = sidecarGateway;
        this.outcomeRecorder = outcomeRecorder;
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
        log.info("开始编译自然语言 Flink CEP 规则: naturalLanguageLength={}, symbol={}",
                naturalLanguage == null ? 0 : naturalLanguage.length(), defaultSymbol);
        rejectNaturalLanguageWindowExceeded(naturalLanguage);

        String rawJson = null;
        boolean sidecarResult = false;
        if (sidecarGateway.isEnabled()) {
            try {
                CepCompileRequestDto requestDto = CepCompileRequestDto.builder()
                        .naturalLanguage(naturalLanguage)
                        .defaultSymbol(defaultSymbol)
                        .build();

                CepCompileResponseDto responseDto = sidecarGateway.post(
                        "/api/cognition/cep/compile",
                        requestDto,
                        CepCompileResponseDto.class);
                rawJson = responseDto == null ? null : responseDto.getCompiledRuleJson();
                if (rawJson == null || rawJson.isBlank()) {
                    recordFallback(CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
                } else {
                    sidecarResult = true;
                }
            } catch (Exception e) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
                log.warn("Python Sidecar CEP 编译失败，将降级到本地正则解析: type={}",
                        e.getClass().getSimpleName());
            }
        } else {
            recordFallback(CognitionSidecarOutcomeRecorder.Reason.DISABLED);
        }

        if (rawJson == null) {
            log.info("触发本地正则引擎确定性降级编译...");
            rawJson = compileWithLocalRegex(naturalLanguage, defaultSymbol);
        }

        try {
            enforceRuleGuard(rawJson);
            if (sidecarResult) {
                outcomeRecorder.record(
                        CognitionSidecarOutcomeRecorder.Capability.CEP_COMPILE,
                        CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR,
                        CognitionSidecarOutcomeRecorder.Reason.NONE);
                log.info("Python Sidecar CEP 编译成功");
            }
            return rawJson;
        } catch (IllegalArgumentException e) {
            if (sidecarResult) {
                outcomeRecorder.record(
                        CognitionSidecarOutcomeRecorder.Capability.CEP_COMPILE,
                        CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED,
                        CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
            }
            throw e;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            if (sidecarResult) {
                recordFallback(CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE);
                String fallbackJson = compileWithLocalRegex(naturalLanguage, defaultSymbol);
                try {
                    enforceRuleGuard(fallbackJson);
                    return fallbackJson;
                } catch (com.fasterxml.jackson.core.JsonProcessingException fallbackError) {
                    throw new IllegalStateException("本地 CEP 规则生成了无效 JSON", fallbackError);
                }
            }
            log.error("解析编译出的 CEP JSON IR 发生异常. rawContent='{}'", rawJson, e);
            throw new RuntimeException("大模型编译 JSON IR 格式错乱，原因为: " + e.getMessage());
        }
    }

    /** 在调用外部编译器前先拦截自然语言中的超长窗口，避免无效规则进入下游。 */
    private void rejectNaturalLanguageWindowExceeded(String naturalLanguage) {
        if (naturalLanguage == null || naturalLanguage.isBlank()) {
            return;
        }
        Matcher matcher = Pattern.compile("(\\d+)\\s*(分钟|小时|天)").matcher(naturalLanguage);
        if (!matcher.find()) {
            return;
        }
        int minutes = Integer.parseInt(matcher.group(1));
        minutes = switch (matcher.group(2)) {
            case "小时" -> Math.multiplyExact(minutes, 60);
            case "天" -> Math.multiplyExact(minutes, 1440);
            default -> minutes;
        };
        if (minutes > 1440) {
            throw new IllegalArgumentException("规则滑动窗口最大不得超过 24 小时，防止 Flink 集群状态爆炸");
        }
    }

    private void enforceRuleGuard(String rawJson) throws com.fasterxml.jackson.core.JsonProcessingException {
        JsonNode root = objectMapper.readTree(rawJson);
        if (root == null || !root.isObject()) {
            throw new com.fasterxml.jackson.core.JsonParseException(null, "CEP JSON IR 必须是对象");
        }
        int windowSizeMinutes = 10;
        if (root.has("windowSizeMinutes")) {
            windowSizeMinutes = root.get("windowSizeMinutes").asInt();
        } else if (root.has("window_size_minutes")) {
            windowSizeMinutes = root.get("window_size_minutes").asInt();
        }

        log.info("Flink CEP Rule 编译解析成功: ruleNamePresent={}, windowSizeMinutes={} 分钟",
                root.has("ruleName") && !root.get("ruleName").asText().isBlank(), windowSizeMinutes);
        if (windowSizeMinutes > 1440) {
            log.error("Flink CEP 规则编译被拦截: 滑动窗口为 {} 分钟, 超过硬限制 1440 分钟(24小时)!", windowSizeMinutes);
            throw new IllegalArgumentException("规则滑动窗口最大不得超过 24 小时，防止 Flink 集群状态爆炸");
        }
        // 控制面与 Flink 运行时复用同一份公共 IR 契约，避免“编译成功、提交必败”。
        CepRuleDefinition.parse(rawJson);
    }

    private void recordFallback(CognitionSidecarOutcomeRecorder.Reason reason) {
        outcomeRecorder.record(
                CognitionSidecarOutcomeRecorder.Capability.CEP_COMPILE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.DETERMINISTIC_FALLBACK,
                reason);
    }

    /**
     * 基于精密本地正则和中文关键字的高效 Flink CEP 编译器（100% 确定性保底逻辑）。
     */
    private String compileWithLocalRegex(String naturalLanguage, String defaultSymbol) {
        try {
            // 第一步：提取滑动窗口。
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

            // 第二步：提取交易对。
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

            // 第三步：构建 JSON IR 树。
            ObjectNode rootNode = objectMapper.createObjectNode();
            rootNode.put("ruleName", "本地正则规则引擎编译: " + naturalLanguage);
            rootNode.put("symbol", symbol);
            rootNode.put("interval", "1m");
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
                    // PRICE_DROP 的观测值是正数跌幅百分比：(open-close)/open*100。
                    // “下跌 2%”应在跌幅大于阈值时触发，而不是小于阈值时触发。
                    operator = "GREATER_THAN";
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

            if (stepsNode.size() > 2) {
                throw new IllegalArgumentException("当前规则 dry-run 仅支持一到两个有序步骤");
            }

            if (stepsNode.isEmpty()) {
                throw new IllegalArgumentException("当前规则超出无 LLM 确定性编译范围，请配置 LLM 或使用受支持条件");
            }

            rootNode.set("steps", stepsNode);
            return objectMapper.writeValueAsString(rootNode);

        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.error("本地正则编译 Flink CEP 规则发生严重异常: {}", e.getMessage(), e);
            return "{\"ruleName\":\"Fallback\",\"symbol\":\"" + defaultSymbol + "\",\"interval\":\"1m\",\"windowSizeMinutes\":10,\"steps\":[{\"patternName\":\"prev\",\"conditionType\":\"PRICE_SPIKE\",\"operator\":\"GREATER_THAN\",\"value\":\"2.0\"}]}";
        }
    }

    /**
     * CEP 编译请求 DTO。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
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
    public static class CepCompileResponseDto {
        private String compiledRuleJson;
    }
}
