package com.crypto.common.cep;

/** 命中时的不可变指标事实；分子、分母和阈值使用字符串跨越 JSON 数值精度边界。 */
public record CepConditionEvidence(
        int stepIndex,
        String patternName,
        long matchedAtMs,
        CepRuleDefinition.ConditionType conditionType,
        CepRuleDefinition.Operator operator,
        String threshold,
        Integer observationWindowMinutes,
        String numerator,
        String denominator,
        long startTimeMs,
        long endTimeMs) implements java.io.Serializable {

    public static CepConditionEvidence matched(int stepIndex, String patternName, long matchedAtMs,
            CepRuleDefinition.Condition condition, CepMetricObservation observation) {
        if (observation == null || !observation.matches(condition)) {
            throw new IllegalArgumentException("CEP match is missing a satisfied observation");
        }
        return new CepConditionEvidence(stepIndex, patternName, matchedAtMs, condition.conditionType(),
                condition.operator(), condition.value().toPlainString(), condition.observationWindowMinutes(),
                observation.getNumerator().toPlainString(), observation.getDenominator().toPlainString(),
                observation.getStartTimeMs(), observation.getEndTimeMs());
    }

    public String description() {
        String label = switch (conditionType) {
            case PRICE_SPIKE -> "累计涨幅";
            case PRICE_DROP -> "累计跌幅";
            case VOLUME_ANOMALY -> "相邻等长窗成交量倍数";
            case VOLATILITY_ANOMALY -> "窗口振幅";
            case PRICE_ABOVE, PRICE_BELOW -> "收盘价";
        };
        String comparison = switch (operator) {
            case GREATER_THAN -> ">";
            case GREATER_THAN_OR_EQUAL -> ">=";
            case LESS_THAN -> "<";
            case LESS_THAN_OR_EQUAL -> "<=";
        };
        String unit = switch (conditionType) {
            case PRICE_SPIKE, PRICE_DROP, VOLATILITY_ANOMALY -> "%";
            case VOLUME_ANOMALY -> "倍";
            default -> "";
        };
        return "步骤 " + (stepIndex + 1) + " " + label + " (" + numerator + " / " + denominator + ")"
                + unit + " " + comparison + " " + threshold + unit
                + (observationWindowMinutes == null ? "" : "，观察 " + observationWindowMinutes + " 分钟");
    }
}
