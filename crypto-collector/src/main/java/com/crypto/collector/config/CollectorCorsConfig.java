package com.crypto.collector.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;
import java.util.List;

/**
 * Restricts browser access to collector health/status endpoints.
 */
@Slf4j
@Configuration
public class CollectorCorsConfig implements WebMvcConfigurer {

    private static final String DEFAULT_ALLOWED_ORIGINS =
            "http://localhost:5173,http://localhost:3000,http://localhost:80,http://localhost:38000";

    @Value("${collector.web.allowed-origins:${COLLECTOR_CORS_ALLOWED_ORIGINS:"
            + DEFAULT_ALLOWED_ORIGINS + "}}")
    private String allowedOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> origins = resolvedAllowedOrigins();
        registry.addMapping("/collector/**")
                .allowedOrigins(origins.toArray(String[]::new))
                .allowedMethods("GET", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600L);
        if (origins.contains("*")) {
            log.warn("Collector CORS allows wildcard origin. Configure COLLECTOR_CORS_ALLOWED_ORIGINS for production.");
        } else {
            log.info("Collector CORS configured for origins: {}", origins);
        }
    }

    List<String> resolvedAllowedOrigins() {
        String raw = allowedOrigins == null || allowedOrigins.isBlank()
                ? DEFAULT_ALLOWED_ORIGINS
                : allowedOrigins;
        List<String> origins = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .distinct()
                .toList();
        return origins.isEmpty() ? List.of(DEFAULT_ALLOWED_ORIGINS.split(",")) : origins;
    }
}
