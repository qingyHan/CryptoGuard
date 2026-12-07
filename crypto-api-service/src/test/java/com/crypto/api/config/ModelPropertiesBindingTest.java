package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelPropertiesBindingTest {

    @Test
    void deploymentEnvironmentNamesShouldBindTrainingConfiguration() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        Map.of(
                                "CRYPTO_MODEL_TRAINING_ENABLED", "true",
                                "CRYPTO_MODEL_FEATURE_PROCESSING_DELAY_MS", "45000",
                                "CRYPTO_MODEL_TRAINING_ARTIFACT_ROOT", "var/model-training")));

        ModelProperties properties = Binder.get(environment)
                .bind("crypto.model", ModelProperties.class)
                .orElseThrow(() -> new AssertionError("model properties did not bind"));

        assertTrue(properties.getTraining().isEnabled());
        assertEquals("var/model-training", properties.getTraining().getArtifactRoot());
        assertEquals(45000L, properties.getFeatureProcessingDelayMs());
    }
}
