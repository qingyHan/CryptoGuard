package com.crypto.flink.cep;

import com.crypto.common.cep.CepMetricObservation;
import com.crypto.common.cep.CepRuleDefinition;
import org.apache.flink.cep.pattern.conditions.IterativeCondition;

/** 同一步的全部条件必须在同一已闭合事件上成立，未知指标不能成为匹配。 */
public final class CepRuleCondition extends IterativeCondition<CepKlineEvent> {
    private final CepRuleDefinition.Step step;
    private final int observationOffset;

    public CepRuleCondition(CepRuleDefinition.Step step, int observationOffset) {
        if (observationOffset < 0) {
            throw new IllegalArgumentException("CEP observation offset cannot be negative");
        }
        this.step = step;
        this.observationOffset = observationOffset;
    }

    @Override
    public boolean filter(CepKlineEvent event, Context<CepKlineEvent> context) {
        CepMetricObservation[] observations = event == null ? null : event.getObservations();
        if (observations == null || observations.length < observationOffset + step.conditions().size()) {
            return false;
        }
        for (int i = 0; i < step.conditions().size(); i++) {
            CepMetricObservation observation = observations[observationOffset + i];
            if (observation == null || !observation.matches(step.conditions().get(i))) {
                return false;
            }
        }
        return true;
    }
}
