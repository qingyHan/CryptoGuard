package com.crypto.api.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionCredentialIsolationValidatorTest {

    private static final String JWT_ACTIVE =
            "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-ABcdefgh";
    private static final String JWT_ROTATION =
            "ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210_-ZYXwvuts";
    private static final String JAVA_ACTIVE =
            "MnOpQrStUvWxYz0123456789_-AbCdEfGhIjKlMnOpQrSt";
    private static final String JAVA_ROTATION =
            "QrStUvWxYz0123456789_-AbCdEfGhIjKlMnOpQrStUvWx";
    private static final String COGNITION_ACTIVE =
            "UvWxYz0123456789_-AbCdEfGhIjKlMnOpQrStUvWxYz01";
    private static final String PRINCIPAL_ACTIVE =
            "QwErTyUiOpAsDfGhJkLzXcVbNm1234567890_-QwErTyUi";

    @Test
    void acceptsPairwiseDistinctProductionRoles() {
        var validator = validator(
                JWT_ACTIVE,
                JWT_ROTATION,
                JAVA_ACTIVE,
                JAVA_ROTATION,
                COGNITION_ACTIVE,
                PRINCIPAL_ACTIVE,
                true,
                "prod");

        assertThatCode(validator::validate).doesNotThrowAnyException();
    }

    @Test
    void rejectsJwtReusedAsJavaInternalToken() {
        var validator = validator(
                JWT_ACTIVE,
                JWT_ROTATION,
                JWT_ACTIVE,
                JAVA_ROTATION,
                COGNITION_ACTIVE,
                PRINCIPAL_ACTIVE,
                true,
                "prod");

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET and JAVA_API_INTERNAL_TOKEN")
                .hasMessageContaining("distinct");
    }

    @Test
    void rejectsOverlapTokenReusedAcrossInternalDirections() {
        var validator = validator(
                JWT_ACTIVE,
                JWT_ROTATION,
                JAVA_ACTIVE,
                COGNITION_ACTIVE,
                COGNITION_ACTIVE,
                PRINCIPAL_ACTIVE,
                true,
                "production");

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JAVA_API_INTERNAL_TOKEN_ROTATION")
                .hasMessageContaining("COGNITION_PY_INTERNAL_TOKEN");
    }

    @Test
    void requiresOutboundCognitionTokenWhenSidecarIsEnabled() {
        var validator = validator(
                JWT_ACTIVE,
                "",
                JAVA_ACTIVE,
                "",
                "",
                PRINCIPAL_ACTIVE,
                true,
                "prod");

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COGNITION_PY_INTERNAL_TOKEN must be configured");
    }

    @Test
    void rejectsSurroundingWhitespaceBeforeComparingRoles() {
        var validator = validator(
                JWT_ACTIVE,
                "",
                " " + JAVA_ACTIVE,
                "",
                COGNITION_ACTIVE,
                PRINCIPAL_ACTIVE,
                true,
                "prod");

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("surrounding whitespace");
    }

    @Test
    void leavesDevelopmentConfigurationToExistingFailClosedComponents() {
        var validator = validator("short", "", "", "", "", "", true, "dev");

        assertThatCode(validator::validate).doesNotThrowAnyException();
    }

    private static ProductionCredentialIsolationValidator validator(
            String jwtActive,
            String jwtRotation,
            String javaActive,
            String javaRotation,
            String cognitionActive,
            String principalSigningSecret,
            boolean cognitionEnabled,
            String profile) {
        SecurityConfigProperties properties = new SecurityConfigProperties();
        properties.getJwt().setSecret(jwtActive);
        properties.getJwt().setRotationSecret(jwtRotation);
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return new ProductionCredentialIsolationValidator(
                properties,
                javaActive,
                javaRotation,
                cognitionActive,
                principalSigningSecret,
                "",
                cognitionEnabled,
                environment);
    }
}
