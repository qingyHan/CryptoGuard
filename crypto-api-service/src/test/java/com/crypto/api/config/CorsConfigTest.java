package com.crypto.api.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
