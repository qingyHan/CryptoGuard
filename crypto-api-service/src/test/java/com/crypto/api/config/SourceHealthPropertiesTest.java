package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class SourceHealthPropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Binding.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SourceHealthProperties.class)
    static class Binding {
    }

    @Test
    void bindsObservationPolicyFromItsConfigurationNamespace() {
        context.withPropertyValues("crypto.monitor.source-health.stale-ms=42000",
                        "crypto.monitor.source-health.minor-degraded-ratio=0.2")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    SourceHealthProperties properties = application.getBean(SourceHealthProperties.class);
                    assertThat(properties.getStaleMs()).isEqualTo(42_000L);
                    assertThat(properties.getMinorDegradedRatio()).isEqualTo(0.2d);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"crypto.monitor.source-health.stale-ms=0",
            "crypto.monitor.source-health.minor-degraded-ratio=-0.1",
            "crypto.monitor.source-health.minor-degraded-ratio=1.1"})
    void rejectsInvalidObservationPolicyAtBinding(String property) {
        context.withPropertyValues(property).run(application -> assertThat(application).hasFailed());
    }
}
