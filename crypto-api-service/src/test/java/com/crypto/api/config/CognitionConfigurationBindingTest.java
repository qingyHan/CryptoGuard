package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class CognitionConfigurationBindingTest {

    private static final String JAVA_ACTIVE =
            "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-ABcdefgh";
    private static final String JAVA_ROTATION =
            "ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210_-ZYXwvuts";
    private static final String PYTHON_ACTIVE =
            "MnOpQrStUvWxYz0123456789_-AbCdEfGhIjKlMnOpQrSt";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withPropertyValues(
                    "JAVA_API_INTERNAL_TOKEN=" + JAVA_ACTIVE,
                    "JAVA_API_INTERNAL_TOKEN_ROTATION=" + JAVA_ROTATION,
                    "COGNITION_PY_INTERNAL_TOKEN=" + PYTHON_ACTIVE);

    @Test
    void applicationConfigImportsDirectionalCognitionTokenMappings() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getProperty("cognition.internal-api-token"))
                    .isEqualTo(JAVA_ACTIVE);
            assertThat(context.getEnvironment().getProperty("cognition.internal-api-rotation-token"))
                    .isEqualTo(JAVA_ROTATION);
            assertThat(context.getEnvironment().getProperty("cognition.py.outbound-token"))
                    .isEqualTo(PYTHON_ACTIVE);
        });
    }
}
