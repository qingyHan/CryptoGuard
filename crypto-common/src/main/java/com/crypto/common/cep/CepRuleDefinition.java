package com.crypto.common.cep;

import com.crypto.common.utils.JsonUtil;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.Serializable;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 受约束 CEP JSON IR 的不可变运行时定义。 */
public record CepRuleDefinition(
        String ruleId,
        String ruleVersion,
        String definitionHash,
        String ruleName,
        String symbol,
        String interval,
        int windowSizeMinutes,
        List<Step> steps) implements Serializable {

    private static final BigDecimal MAX_THRESHOLD = new BigDecimal("1000000000000000000");

    private static final Set<String> GREATER_CONDITIONS = Set.of(
            "PRICE_SPIKE", "PRICE_DROP", "VOLATILITY_ANOMALY", "VOLUME_ANOMALY", "PRICE_ABOVE");
    private static final Map<String, Set<String>> OPERATORS = Map.of(
            "PRICE_SPIKE", Set.of("GREATER_THAN", "GREATER_THAN_OR_EQUAL"),
            "PRICE_DROP", Set.of("GREATER_THAN", "GREATER_THAN_OR_EQUAL"),
            "VOLATILITY_ANOMALY", Set.of("GREATER_THAN", "GREATER_THAN_OR_EQUAL"),
            "VOLUME_ANOMALY", Set.of("GREATER_THAN", "GREATER_THAN_OR_EQUAL"),
            "PRICE_ABOVE", Set.of("GREATER_THAN", "GREATER_THAN_OR_EQUAL"),
            "PRICE_BELOW", Set.of("LESS_THAN", "LESS_THAN_OR_EQUAL"));

    public CepRuleDefinition {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public static CepRuleDefinition parse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("cep rule JSON is required");
        }
        try {
            JsonNode root = JsonUtil.fromJsonOrThrow(json, JsonNode.class);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("CEP rule root must be an object");
            }
            String ruleName = requiredText(root, "ruleName");
            String symbol = SymbolUtils.normalizeSymbol(requiredText(root, "symbol"));
            String interval = optionalText(root, "interval", "1m").toLowerCase();
            JsonNode windowNode = root.path("windowSizeMinutes");
            if (!windowNode.isIntegralNumber()) {
                throw new IllegalArgumentException("windowSizeMinutes must be an integer");
            }
            int window = windowNode.asInt(-1);
            JsonNode stepNodes = root.path("steps");
            List<Step> steps = new ArrayList<>();
            if (stepNodes.isArray()) {
                for (JsonNode step : stepNodes) {
                    steps.add(new Step(
                            requiredText(step, "patternName"),
                            requiredText(step, "conditionType").toUpperCase(),
                            requiredText(step, "operator").toUpperCase(),
                            decimal(step, "value")));
                }
            }
            String canonicalIdentity = symbol + "|" + interval + "|" + window + "|" + JsonUtil.toJson(steps);
            String digest = sha256(canonicalIdentity).substring(0, 16);
            String ruleId = optionalText(root, "ruleId", "cep-" + digest);
            String ruleVersion = optionalText(root, "ruleVersion", digest);
            CepRuleDefinition definition = new CepRuleDefinition(
                    ruleId, ruleVersion, digest, ruleName, symbol, interval, window, steps);
            definition.validate();
            return definition;
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("invalid CEP rule JSON", exception);
        }
    }

    public void validate() {
        if (ruleId == null || !ruleId.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("ruleId must be a safe 1-64 character identifier");
        }
        if (ruleVersion == null || !ruleVersion.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("ruleVersion must be a safe 1-64 character identifier");
        }
        if (definitionHash == null || !definitionHash.matches("[0-9a-f]{16}")) {
            throw new IllegalArgumentException("definitionHash must bind the version to canonical rule content");
        }
        if (ruleName == null || ruleName.isBlank() || ruleName.length() > 160) {
            throw new IllegalArgumentException("ruleName must contain 1-160 characters");
        }
        if (symbol == null || !symbol.matches("[A-Z0-9]{1,20}-[A-Z0-9]{1,20}")) {
            throw new IllegalArgumentException("rule symbol must use normalized BASE-QUOTE format");
        }
        if (interval == null || !Set.of("1m", "5m", "15m", "1h").contains(interval)) {
            throw new IllegalArgumentException("rule interval must be one of 1m, 5m, 15m or 1h");
        }
        if (windowSizeMinutes < 1 || windowSizeMinutes > 1440) {
            throw new IllegalArgumentException("windowSizeMinutes must be between 1 and 1440");
        }
        if (steps.size() < 1 || steps.size() > 2) {
            throw new IllegalArgumentException("Flink CEP runtime supports one or two ordered steps");
        }
        Set<String> names = new HashSet<>();
        for (Step step : steps) {
            if (!step.patternName().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")) {
                throw new IllegalArgumentException("unsafe CEP patternName: " + step.patternName());
            }
            if (!names.add(step.patternName())) {
                throw new IllegalArgumentException("duplicate CEP patternName: " + step.patternName());
            }
            Set<String> allowed = OPERATORS.get(step.conditionType());
            if (allowed == null || !allowed.contains(step.operator())) {
                throw new IllegalArgumentException(
                        "unsupported CEP condition/operator: " + step.conditionType() + "/" + step.operator());
            }
            if (step.value() == null || step.value().signum() < 0) {
                throw new IllegalArgumentException("CEP threshold must be a non-negative finite decimal");
            }
            if (GREATER_CONDITIONS.contains(step.conditionType())
                    && step.operator().startsWith("LESS")) {
                throw new IllegalArgumentException("greater-valued condition cannot use a less-than operator");
            }
        }
    }

    private static String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText("").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    private static String optionalText(JsonNode node, String field, String fallback) {
        String value = node.path(field).asText("").trim();
        return value.isEmpty() ? fallback : value;
    }

    private static BigDecimal decimal(JsonNode node, String field) {
        try {
            BigDecimal value = new BigDecimal(requiredText(node, field)).stripTrailingZeros();
            if (value.signum() < 0 || value.precision() > 38 || value.scale() > 18
                    || value.compareTo(MAX_THRESHOLD) > 0) {
                throw new IllegalArgumentException(
                        field + " must be non-negative, at most 18 decimals and no greater than 1e18");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(field + " must be a finite decimal", exception);
        }
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    public record Step(
            String patternName,
            String conditionType,
            String operator,
            BigDecimal value) implements Serializable {
    }
}
