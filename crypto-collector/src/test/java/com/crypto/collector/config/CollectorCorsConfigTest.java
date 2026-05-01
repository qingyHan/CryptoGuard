package com.crypto.collector.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CollectorCorsConfigTest {

    @Test
    void shouldResolveDistinctConfiguredOrigins() {
        CollectorCorsConfig config = new CollectorCorsConfig();
        ReflectionTestUtils.setField(config, "allowedOrigins",
                " http://localhost:5173,https://ops.example.com,http://localhost:5173, ");

        assertEquals(List.of("http://localhost:5173", "https://ops.example.com"),
                config.resolvedAllowedOrigins());
    }

    @Test
    void shouldFallbackToLocalDevelopmentOriginsWhenBlank() {
        CollectorCorsConfig config = new CollectorCorsConfig();
        ReflectionTestUtils.setField(config, "allowedOrigins", " ");

        assertEquals(List.of(
                        "http://localhost:5173",
                        "http://localhost:3000",
                        "http://localhost:80",
                        "http://localhost:38000"),
                config.resolvedAllowedOrigins());
    }
}
