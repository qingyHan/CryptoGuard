package com.crypto.api.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 策略类型 → 参数模式（必填、范围、是否整数）的注册表，校验与 {@link StrategyMonitorService} 的执行共用。
 *
 * <p>引擎只执行能从这里读出合规参数的策略：参数缺失或越界的旧配置不再被默认值或截断「修好」后执行。
 * {@code PRICE_ALERT}、{@code VOLATILITY_ALERT} 曾被接受保存，但引擎从未实现，校验时拒绝。</p>
 */
public final class StrategyParameterRules {

    /** 一项不合格的原因：字段（参数为 {@code parameters.<键>}）、代码与写给人看的说明。 */
    public record Problem(String field, String code, String message) {
    }

    private record Rule(String key, BigDecimal min, BigDecimal max, boolean integer) {
    }

    private static final Map<String, Rule> PARAMETER_RULES = loadParameterRules();

    private static final Rule THRESHOLD = rule("threshold");
    private static final Rule TIME_WINDOW = rule("timeWindow");
    private static final Rule MULTIPLIER = rule("multiplier");
    private static final Rule BASE_WINDOW = rule("baseWindow");
    private static final Rule MIN_AMOUNT = rule("minAmount");

    private static final Map<String, List<Rule>> EXECUTED = Map.of(
            "PRICE_SPIKE", List.of(THRESHOLD, TIME_WINDOW),
            "PRICE_DROP", List.of(THRESHOLD, TIME_WINDOW),
            "VOLUME_ANOMALY", List.of(MULTIPLIER, BASE_WINDOW),
            "VOLUME_ALERT", List.of(MULTIPLIER, BASE_WINDOW),
            "WHALE_TRADE", List.of(MIN_AMOUNT),
            "WHALE_ALERT", List.of(MIN_AMOUNT));

    private static final Set<String> NOT_EXECUTED = Set.of("PRICE_ALERT", "VOLATILITY_ALERT");

    /** 已校验的参数值，键与范围同 {@link #check}。 */
    public static final class Values {
        private final Map<String, BigDecimal> values;

        private Values(Map<String, BigDecimal> values) {
            this.values = Map.copyOf(values);
        }

        public double decimal(String key) {
            return require(key).doubleValue();
        }

        public int whole(String key) {
            return require(key).intValueExact();
        }

        private BigDecimal require(String key) {
            BigDecimal value = values.get(key);
            if (value == null) {
                throw new IllegalArgumentException("参数 " + key + " 不属于这一策略类型");
            }
            return value;
        }
    }

    private StrategyParameterRules() {
    }

    /** API 打包与前端构建读取同一合同；缺失或损坏必须失败，不能退回另一套数字。 */
    private static Map<String, Rule> loadParameterRules() {
        try (InputStream input = StrategyParameterRules.class.getClassLoader()
                .getResourceAsStream("contracts/strategy-parameters.json")) {
            if (input == null) throw new IllegalStateException("strategy_parameter_contract_unavailable");
            JsonNode contract = new ObjectMapper()
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
                            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(input);
            if (contract == null || !"strategy-parameters-v1".equals(contract.path("version").textValue())
                    || !contract.path("parameters").isObject()) {
                throw new IllegalStateException("strategy_parameter_contract_invalid");
            }
            Map<String, Rule> rules = new HashMap<>();
            var fields = contract.get("parameters").fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                JsonNode spec = entry.getValue();
                if (!spec.path("min").isNumber() || !spec.path("max").isNumber() || !spec.path("integer").isBoolean()) {
                    throw new IllegalStateException("strategy_parameter_contract_invalid");
                }
                BigDecimal min = spec.get("min").decimalValue();
                BigDecimal max = spec.get("max").decimalValue();
                boolean integer = spec.get("integer").booleanValue();
                if (min.compareTo(max) > 0 || integer && (min.stripTrailingZeros().scale() > 0 || max.stripTrailingZeros().scale() > 0)) {
                    throw new IllegalStateException("strategy_parameter_contract_invalid");
                }
                rules.put(entry.getKey(), new Rule(entry.getKey(), min, max, integer));
            }
            return Map.copyOf(rules);
        } catch (IOException failure) {
            throw new IllegalStateException("strategy_parameter_contract_unavailable", failure);
        }
    }

    private static Rule rule(String key) {
        Rule rule = PARAMETER_RULES.get(key);
        if (rule == null) throw new IllegalStateException("strategy_parameter_contract_missing_rule");
        return rule;
    }

    private static String normalize(String type) {
        return type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
    }

    /** 引擎是否执行这一类型。 */
    public static boolean executes(String type) {
        return EXECUTED.containsKey(normalize(type));
    }

    /** 类型与参数的全部问题；空表示合规。 */
    public static List<Problem> check(String type, Map<String, Object> parameters) {
        String normalized = normalize(type);
        if (NOT_EXECUTED.contains(normalized)) {
            return List.of(new Problem("strategyType", "UNSUPPORTED_TYPE",
                    "策略类型 " + normalized + " 引擎不执行，不能保存；已有的这类策略可以停用或删除"));
        }
        List<Rule> rules = EXECUTED.get(normalized);
        if (rules == null) {
            return List.of(new Problem("strategyType", "INVALID_TYPE", "未知的策略类型：" + type));
        }
        List<Problem> problems = new ArrayList<>();
        for (Rule rule : rules) {
            Object raw = parameters == null ? null : parameters.get(rule.key());
            problemOf(rule, raw).ifPresent(problems::add);
        }
        return problems;
    }

    /** 合规时给出引擎要用的值；不合规时为空，引擎不执行这一策略。 */
    public static Optional<Values> values(String type, Map<String, Object> parameters) {
        if (!check(type, parameters).isEmpty()) {
            return Optional.empty();
        }
        Map<String, BigDecimal> values = new HashMap<>();
        for (Rule rule : EXECUTED.get(normalize(type))) {
            values.put(rule.key(), decimalOf(parameters.get(rule.key())));
        }
        return Optional.of(new Values(values));
    }

    private static Optional<Problem> problemOf(Rule rule, Object raw) {
        String field = "parameters." + rule.key();
        if (raw == null || (raw instanceof String text && text.isBlank())) {
            return Optional.of(new Problem(field, "REQUIRED", rule.key() + " 必填"));
        }
        BigDecimal value = decimalOf(raw);
        if (value == null) {
            return Optional.of(new Problem(field, "NOT_A_NUMBER", rule.key() + " 须为数字，收到：" + raw));
        }
        if (rule.integer() && value.stripTrailingZeros().scale() > 0) {
            return Optional.of(new Problem(field, "NOT_INTEGER", rule.key() + " 须为整数，收到：" + raw));
        }
        if (value.compareTo(rule.min()) < 0 || value.compareTo(rule.max()) > 0) {
            return Optional.of(new Problem(field, "OUT_OF_RANGE", rule.key() + " 须在 "
                    + rule.min().toPlainString() + " 到 " + rule.max().toPlainString() + " 之间，收到：" + raw));
        }
        return Optional.empty();
    }

    private static BigDecimal decimalOf(Object raw) {
        if (raw instanceof BigDecimal decimal) {
            return decimal;
        }
        if (raw instanceof Number || raw instanceof String) {
            try {
                return new BigDecimal(raw.toString().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
