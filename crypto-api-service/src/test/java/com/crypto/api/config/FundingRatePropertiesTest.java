package com.crypto.api.config;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class FundingRatePropertiesTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void 默认配置应满足采集和告警约束() {
        assertThat(validator.validate(new FundingRateProperties())).isEmpty();
    }

    @Test
    void 严重阈值低于预警阈值时应拒绝启动配置() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setFundingWarningRate(new BigDecimal("0.002"));
        properties.setFundingCriticalRate(new BigDecimal("0.001"));

        assertThat(validator.validate(properties))
                .anyMatch(violation -> violation.getPropertyPath().toString().equals("thresholdOrderValid"));
    }
}
