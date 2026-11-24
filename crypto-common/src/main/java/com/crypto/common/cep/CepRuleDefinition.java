package com.crypto.common.cep;

import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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

/** CEP IR v2：组内同时满足，组间按事件时间先后匹配。 */
public record CepRuleDefinition(
        String ruleId, String ruleVersion, String definitionHash, String ruleName,
        String symbol, String interval, Integer sequenceWindowMinutes,
        List<Step> steps) implements Serializable {

    public static final int SCHEMA_VERSION = 2;
    public static final int MAX_RULE_BYTES = 64 * 1024;
    public static final int MAX_WINDOW_MINUTES = 1440;
    public static final int MAX_STEPS = 2;
    public static final int MAX_CONDITIONS_PER_STEP = 2;
    private static final BigDecimal MAX_THRESHOLD = new BigDecimal("1e18");
    private static final Map<String, Integer> INTERVAL_MINUTES = Map.of("1m", 1, "5m", 5, "15m", 15, "1h", 60);
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public CepRuleDefinition {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public static CepRuleDefinition parse(String json) {
        if (json == null || json.isBlank() || json.getBytes(StandardCharsets.UTF_8).length > MAX_RULE_BYTES) {
            throw new IllegalArgumentException("CEP rule must contain 1-65536 UTF-8 bytes");
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            fields(root, Set.of("schemaVersion", "ruleId", "ruleVersion", "ruleName", "symbol", "interval",
                    "sequenceWindowMinutes", "steps"));
            if (integer(root, "schemaVersion") != SCHEMA_VERSION) {
                throw new IllegalArgumentException("CEP schemaVersion must be 2; recompile old rules");
            }
            String name = text(root, "ruleName");
            String symbol = SymbolUtils.normalizeSymbol(text(root, "symbol"));
            String interval = text(root, "interval");
            Integer sequenceWindow = root.has("sequenceWindowMinutes") ? integer(root, "sequenceWindowMinutes") : null;
            List<Step> steps = new ArrayList<>();
            for (JsonNode step : array(root, "steps", MAX_STEPS)) {
                fields(step, Set.of("patternName", "conditions"));
                List<Condition> conditions = new ArrayList<>();
                for (JsonNode condition : array(step, "conditions", MAX_CONDITIONS_PER_STEP)) {
                    fields(condition, Set.of("conditionType", "operator", "value", "observationWindowMinutes"));
                    conditions.add(new Condition(
                            ConditionType.valueOf(text(condition, "conditionType")),
                            Operator.valueOf(text(condition, "operator")), decimal(condition, "value"),
                            condition.has("observationWindowMinutes") ? integer(condition, "observationWindowMinutes") : null));
                }
                steps.add(new Step(text(step, "patternName"), conditions));
            }
            String digest = digest(symbol, interval, sequenceWindow, steps);
            CepRuleDefinition rule = new CepRuleDefinition(
                    root.has("ruleId") ? text(root, "ruleId") : "cep-" + digest,
                    root.has("ruleVersion") ? text(root, "ruleVersion") : digest,
                    digest, name, symbol, interval, sequenceWindow, steps);
            rule.validate();
            return rule;
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("invalid CEP rule JSON", exception);
        }
    }

    public void validate() {
        if (ruleId == null || !ruleId.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")
                || ruleVersion == null || !ruleVersion.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("CEP ruleId/ruleVersion must be safe 1-64 character identifiers");
        }
        if (ruleName == null || ruleName.isBlank() || ruleName.codePointCount(0, ruleName.length()) > 160) {
            throw new IllegalArgumentException("ruleName must contain 1-160 characters");
        }
        if (symbol == null || !symbol.matches("[A-Z0-9]{1,20}-[A-Z0-9]{1,20}")) {
            throw new IllegalArgumentException("rule symbol must use normalized BASE-QUOTE format");
        }
        if (!INTERVAL_MINUTES.containsKey(interval == null ? "" : interval)) {
            throw new IllegalArgumentException("rule interval must be one of 1m, 5m, 15m or 1h");
        }
        if (steps.isEmpty() || steps.size() > MAX_STEPS) {
            throw new IllegalArgumentException("CEP supports one or two ordered steps");
        }
        if (steps.size() == 1 && sequenceWindowMinutes != null) {
            throw new IllegalArgumentException("a single step cannot have a sequenceWindowMinutes");
        }
        if (steps.size() == 2) {
            window(sequenceWindowMinutes, "sequenceWindowMinutes");
            if (sequenceWindowMinutes <= intervalMinutes()) {
                throw new IllegalArgumentException("sequenceWindowMinutes must allow a later interval before the exclusive deadline");
            }
        }
        Set<String> names = new HashSet<>();
        for (Step step : steps) {
            if (!names.add(step.patternName())) {
                throw new IllegalArgumentException("duplicate CEP patternName");
            }
            for (Condition condition : step.conditions()) {
                if (condition.observationWindowMinutes() != null
                        && condition.observationWindowMinutes() % intervalMinutes() != 0) {
                    throw new IllegalArgumentException("observationWindowMinutes must be a multiple of interval minutes");
                }
            }
        }
        if (!digest(symbol, interval, sequenceWindowMinutes, steps).equals(definitionHash)) {
            throw new IllegalArgumentException("definitionHash must bind canonical CEP rule content");
        }
    }

    public int intervalMinutes() {
        Integer minutes = INTERVAL_MINUTES.get(interval);
        if (minutes == null) {
            throw new IllegalArgumentException("unsupported CEP interval");
        }
        return minutes;
    }

    /** 包含放量指标前置等长基线；绝对价格仅需当前一根。 */
    public int requiredHistoryMinutes() {
        return steps.stream().flatMap(step -> step.conditions().stream())
                .mapToInt(condition -> condition.observationWindowMinutes() == null ? intervalMinutes()
                        : condition.observationWindowMinutes() * (condition.conditionType() == ConditionType.VOLUME_ANOMALY ? 2 : 1))
                .max().orElse(intervalMinutes());
    }

    public enum ConditionType {
        PRICE_SPIKE, PRICE_DROP, VOLATILITY_ANOMALY, VOLUME_ANOMALY, PRICE_ABOVE, PRICE_BELOW;

        public boolean windowed() {
            return this != PRICE_ABOVE && this != PRICE_BELOW;
        }
    }

    public enum Operator {
        GREATER_THAN, GREATER_THAN_OR_EQUAL, LESS_THAN, LESS_THAN_OR_EQUAL;

        public boolean test(int comparison) {
            return switch (this) {
                case GREATER_THAN -> comparison > 0;
                case GREATER_THAN_OR_EQUAL -> comparison >= 0;
                case LESS_THAN -> comparison < 0;
                case LESS_THAN_OR_EQUAL -> comparison <= 0;
            };
        }
    }

    public record Condition(ConditionType conditionType, Operator operator, BigDecimal value,
                            Integer observationWindowMinutes) implements Serializable {
        public Condition {
            if (conditionType == null || operator == null || value == null) {
                throw new IllegalArgumentException("CEP conditionType, operator and value are required");
            }
            value = value.stripTrailingZeros();
            if (value.signum() < 0 || value.precision() > 38 || value.scale() > 18 || value.compareTo(MAX_THRESHOLD) > 0) {
                throw new IllegalArgumentException("CEP value must be non-negative, at most 18 decimals and no greater than 1e18");
            }
            boolean less = operator == Operator.LESS_THAN || operator == Operator.LESS_THAN_OR_EQUAL;
            if (less != (conditionType == ConditionType.PRICE_BELOW)) {
                throw new IllegalArgumentException("unsupported CEP condition/operator direction");
            }
            if (conditionType.windowed()) {
                window(observationWindowMinutes, "observationWindowMinutes");
            } else if (observationWindowMinutes != null) {
                throw new IllegalArgumentException("absolute price cannot have an observationWindowMinutes");
            }
        }
    }

    public record Step(String patternName, List<Condition> conditions) implements Serializable {
        public Step {
            if (patternName == null || !patternName.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")) {
                throw new IllegalArgumentException("unsafe CEP patternName");
            }
            if (conditions == null || conditions.isEmpty() || conditions.size() > MAX_CONDITIONS_PER_STEP) {
                throw new IllegalArgumentException("each CEP step requires one or two simultaneous conditions");
            }
            conditions = List.copyOf(conditions);
        }
    }

    private static void window(Integer value, String field) {
        if (value == null || value < 1 || value > MAX_WINDOW_MINUTES) {
            throw new IllegalArgumentException(field + " must be between 1 and 1440 minutes");
        }
    }

    private static void fields(JsonNode node, Set<String> allowed) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("CEP objects must be JSON objects");
        }
        node.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) {
                throw new IllegalArgumentException("unsupported CEP field: " + field);
            }
        });
    }

    private static JsonNode array(JsonNode node, String field, int maximum) {
        JsonNode value = node.path(field);
        if (!value.isArray() || value.isEmpty() || value.size() > maximum) {
            throw new IllegalArgumentException(field + " requires 1-" + maximum + " items");
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException(field + " must be nonempty text");
        }
        return value.textValue().strip();
    }

    private static int integer(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(field + " must be an exact JSON integer");
        }
        return value.intValue();
    }

    private static BigDecimal decimal(JsonNode node, String field) {
        JsonNode value = node.path(field);
        // 阈值用字符串传输，避免跨语言 JSON 解码先丢失十进制精度。
        if (!value.isTextual()) {
            throw new IllegalArgumentException(field + " must be a decimal string");
        }
        try {
            return new BigDecimal(value.textValue());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(field + " must be a finite decimal", exception);
        }
    }

    private static String digest(String symbol, String interval, Integer sequenceWindow, List<Step> steps) {
        try {
            String canonical = SCHEMA_VERSION + "|" + symbol + "|" + interval + "|" + sequenceWindow
                    + "|" + MAPPER.writeValueAsString(steps);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (Exception exception) {
            throw new IllegalStateException("cannot bind CEP rule identity", exception);
        }
    }
}
