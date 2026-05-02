package com.crypto.api.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SecurityConfigPropertiesTest {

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
    void defaultExpiration_isCorrect() {
        SecurityConfigProperties props = new SecurityConfigProperties();
        assertEquals(86400000L, props.getJwt().getExpiration());     // 24h
        assertEquals(604800000L, props.getJwt().getRefreshExpiration()); // 7d
    }
}
