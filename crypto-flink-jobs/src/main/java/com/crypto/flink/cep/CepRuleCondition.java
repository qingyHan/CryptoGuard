package com.crypto.flink.cep;

import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.entity.KlineData;
import org.apache.flink.cep.pattern.conditions.IterativeCondition;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** JSON IR 单步条件到 Flink CEP {@link IterativeCondition} 的确定性映射。 */
public final class CepRuleCondition extends IterativeCondition<CepKlineEvent> {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private final CepRuleDefinition.Step step;

    public CepRuleCondition(CepRuleDefinition.Step step) {
        this.step = step;
    }

    @Override
    public boolean filter(CepKlineEvent event, Context<CepKlineEvent> context) {
        BigDecimal actual = observedValue(event);
        if (actual == null) {
            return false;
        }
        int comparison = actual.compareTo(step.value());
        return switch (step.operator()) {
            case "GREATER_THAN" -> comparison > 0;
            case "GREATER_THAN_OR_EQUAL" -> comparison >= 0;
            case "LESS_THAN" -> comparison < 0;
            case "LESS_THAN_OR_EQUAL" -> comparison <= 0;
            default -> false;
        };
    }

    BigDecimal observedValue(CepKlineEvent event) {
        KlineData kline = event == null ? null : event.kline();
        if (kline == null) {
            return null;
        }
        return switch (step.conditionType()) {
            case "PRICE_ABOVE", "PRICE_BELOW" -> kline.getClose();
            case "PRICE_SPIKE" -> percentage(kline.getClose(), kline.getOpen());
            case "PRICE_DROP" -> dropPercentage(kline.getOpen(), kline.getClose());
            case "VOLATILITY_ANOMALY" -> rangePercentage(kline);
            case "VOLUME_ANOMALY" -> ratio(kline.getVolume(), event.previousVolume());
            default -> null;
        };
    }

    private BigDecimal percentage(BigDecimal end, BigDecimal start) {
        if (end == null || start == null || start.signum() == 0) {
            return null;
        }
        return end.subtract(start).multiply(HUNDRED).divide(start, 8, RoundingMode.HALF_UP);
    }

    private BigDecimal dropPercentage(BigDecimal open, BigDecimal close) {
        if (open == null || close == null || open.signum() == 0) {
            return null;
        }
        return open.subtract(close).multiply(HUNDRED).divide(open, 8, RoundingMode.HALF_UP);
    }

    private BigDecimal rangePercentage(KlineData kline) {
        if (kline.getHigh() == null || kline.getLow() == null
                || kline.getOpen() == null || kline.getOpen().signum() == 0) {
            return null;
        }
        return kline.getHigh().subtract(kline.getLow()).multiply(HUNDRED)
                .divide(kline.getOpen(), 8, RoundingMode.HALF_UP);
    }

    private BigDecimal ratio(BigDecimal current, BigDecimal previous) {
        if (current == null || previous == null || previous.signum() == 0) {
            return null;
        }
        return current.divide(previous, 8, RoundingMode.HALF_UP);
    }
}
