package com.crypto.api.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CorsConfigTest {

    @Test
    void shouldResolveDistinctConfiguredOrigins() {
        CorsConfig config = new CorsConfig();

        assertEquals(List.of("http://localhost:5173", "https://app.example.com"),
                config.resolveAllowedOrigins(" http://localhost:5173,https://app.example.com,http://localhost:5173, "));
    }

    @Test
    void shouldFallbackToLocalDevelopmentOriginsWhenBlank() {
        CorsConfig config = new CorsConfig();

        assertEquals(List.of(
                        "http://localhost:5173",
                        "http://localhost:3000",
                        "http://localhost:80",
                        "http://localhost:38000"),
                config.resolveAllowedOrigins(" "));
    }

    @Test
    void shouldRejectWildcardOriginInProductionProfile() {
        CorsConfig config = new CorsConfig();

        assertThrows(IllegalStateException.class,
                () -> config.validateAllowedOrigins(List.of("https://app.example.org", "*"), true));
    }

    @Test
    void shouldRejectLocalDevelopmentOriginsInProductionProfile() {
        CorsConfig config = new CorsConfig();

        assertThrows(IllegalStateException.class,
                () -> config.validateAllowedOrigins(List.of("https://app.example.org", "http://localhost:5173"), true));
    }

    @Test
    void shouldAllowWildcardOriginOutsideProductionProfile() {
        CorsConfig config = new CorsConfig();

        config.validateAllowedOrigins(List.of("*"), false);
    }
}
