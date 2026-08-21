package com.crypto.api.config;

import com.crypto.api.security.SecurityConfigProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class SecurityConfigPropertiesTest {

    private static final String GENERATED_ACTIVE =
            "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-ABcdefgh";
    private static final String GENERATED_ROTATION =
            "ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210_-ZYXwvuts";

    @Test
    void validate_withValidSecret_passes() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret("a-sufficiently-long-secret-key-for-jwt-signing-abcd");

        assertDoesNotThrow(props::validate);
    }

    @Test
    void validate_withNullSecret_throwsIllegalState() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        // secret is null by default

        IllegalStateException ex = assertThrows(IllegalStateException.class, props::validate);
        assertTrue(ex.getMessage().contains("JWT secret must be configured"));
    }

    @Test
    void validate_withBlankSecret_throwsIllegalState() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret("   ");

        IllegalStateException ex = assertThrows(IllegalStateException.class, props::validate);
        assertTrue(ex.getMessage().contains("JWT secret must be configured"));
    }

    @Test
    void validate_withEmptySecret_throwsIllegalState() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret("");

        assertThrows(IllegalStateException.class, props::validate);
    }

    @Test
    void validate_shortSecret_throwsIllegalState() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret("short-key");

        IllegalStateException ex = assertThrows(IllegalStateException.class, props::validate);
        assertTrue(ex.getMessage().contains("at least 32 characters"));
    }

    @Test
    void validate_replaceWithSecret_throwsInProductionProfile() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret("replace_with_a_generated_secret_at_least_32_chars");
        ReflectionTestUtils.setField(props, "environment", new MockEnvironment().withProperty("spring.profiles.active", "production"));

        IllegalStateException ex = assertThrows(IllegalStateException.class, props::validate);
        assertTrue(ex.getMessage().contains("replace_with"));
    }

    @Test
    void validate_adminDefaultPattern_throwsInProdProfile() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret("admin123456admin123456admin123456admin123456");
        ReflectionTestUtils.setField(props, "environment", new MockEnvironment().withProperty("spring.profiles.active", "prod"));

        IllegalStateException ex = assertThrows(IllegalStateException.class, props::validate);
        assertTrue(ex.getMessage().contains("admin123456"));
    }

    @Test
    void validate_rotationSecretMustBeStrongAndDistinct() {
        String active = "a-sufficiently-long-secret-key-for-jwt-signing-abcd";
        SecurityConfigProperties duplicate = new SecurityConfigProperties();
        duplicate.getJwt().setSecret(active);
        duplicate.getJwt().setRotationSecret(active);
        assertThrows(IllegalStateException.class, duplicate::validate);

        SecurityConfigProperties shortRotation = new SecurityConfigProperties();
        shortRotation.getJwt().setSecret(active);
        shortRotation.getJwt().setRotationSecret("too-short");
        assertThrows(IllegalStateException.class, shortRotation::validate);
    }

    @Test
    void validate_generatedActiveAndRotationPassInProduction() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        props.getJwt().setSecret(GENERATED_ACTIVE);
        props.getJwt().setRotationSecret(GENERATED_ROTATION);
        ReflectionTestUtils.setField(props, "environment", productionEnvironment());

        assertDoesNotThrow(props::validate);
    }

    @Test
    void validate_rejectsMalformedGeneratedSecretInProduction() {
        SecurityConfigProperties nonCanonical = new SecurityConfigProperties();
        nonCanonical.getJwt().setSecret("AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/AbCdefgh");
        ReflectionTestUtils.setField(nonCanonical, "environment", productionEnvironment());
        assertThrows(IllegalStateException.class, nonCanonical::validate);

        SecurityConfigProperties repetitive = new SecurityConfigProperties();
        repetitive.getJwt().setSecret("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        ReflectionTestUtils.setField(repetitive, "environment", productionEnvironment());
        assertThrows(IllegalStateException.class, repetitive::validate);
    }

    @Test
    void defaultExpiration_isCorrect() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        assertEquals(86400000L, props.getJwt().getExpiration());     // 24h
        assertEquals(604800000L, props.getJwt().getRefreshExpiration()); // 7d
    }

    private MockEnvironment productionEnvironment() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        return environment;
    }
}
