package com.crypto.api.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

@Getter
@Setter
@Validated
@Component
@ConfigurationProperties(prefix = "crypto.monitor.source-health")
public class SourceHealthProperties {
    @Positive
    private long staleMs = 180_000L;

    @DecimalMin("0")
    @DecimalMax("1")
    private double minorDegradedRatio = 0.05d;
}
