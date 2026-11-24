package com.crypto.common.cep;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

/** 可写入 Flink POJO 状态的指标事实；比较使用分式交叉乘法，不先舍入。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public final class CepMetricObservation implements Serializable {
    private Status status;
    private BigDecimal numerator;
    private BigDecimal denominator;
    private long startTimeMs;
    private long endTimeMs;

    public enum Status {
        AVAILABLE, INSUFFICIENT_HISTORY, GAP, INVALID_VALUE, ZERO_BASELINE
    }

    public static CepMetricObservation unknown(Status status, long start, long end) {
        if (status == Status.AVAILABLE) {
            throw new IllegalArgumentException("available observations require a value");
        }
        return new CepMetricObservation(status, null, null, start, end);
    }

    public boolean matches(CepRuleDefinition.Condition condition) {
        return status == Status.AVAILABLE && numerator != null && denominator != null
                && denominator.signum() > 0
                && condition.operator().test(numerator.compareTo(condition.value().multiply(denominator)));
    }
}
