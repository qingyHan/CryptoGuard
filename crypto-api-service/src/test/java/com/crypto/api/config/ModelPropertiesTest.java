package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Binding.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ModelProperties.class)
    static class Binding {
    }

    @Test
    void bindsGatePolicyThroughTheSharedModelConfiguration() {
        context.withPropertyValues("crypto.model.gate.refresh-enabled=false",
                        "crypto.model.gate.refresh-interval-ms=45000", "crypto.model.gate.lookback-hours=48",
                        "crypto.model.gate.scorecard-limit=8", "crypto.model.gate.audit-limit=25")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    ModelProperties.Gate gate = application.getBean(ModelProperties.class).getGate();
                    assertThat(gate.isRefreshEnabled()).isFalse();
                    assertThat(gate.getRefreshIntervalMs()).isEqualTo(45000L);
                    assertThat(gate.getLookbackHours()).isEqualTo(48);
                    assertThat(gate.getScorecardLimit()).isEqualTo(8);
                    assertThat(gate.getAuditLimit()).isEqualTo(25);
                });
    }

    @Test
    void rejectsANonpositiveGateCacheLifetimeAtStartup() {
        context.withPropertyValues("crypto.model.gate.refresh-interval-ms=0")
                .run(application -> assertThat(application).hasFailed());
    }

    @Test
    void bindsAndValidatesTheLiveFeatureProcessingDelay() {
        context.withPropertyValues("crypto.model.feature-processing-delay-ms=30000")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    assertThat(application.getBean(ModelProperties.class).getFeatureProcessingDelayMs()).isEqualTo(30000L);
                });
        context.withPropertyValues("crypto.model.feature-processing-delay-ms=0")
                .run(application -> assertThat(application).hasNotFailed());
        context.withPropertyValues("crypto.model.feature-processing-delay-ms=-1")
                .run(application -> assertThat(application).hasFailed());
    }
}
