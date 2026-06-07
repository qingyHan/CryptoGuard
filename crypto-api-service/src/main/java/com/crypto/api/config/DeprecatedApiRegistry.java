package com.crypto.api.config;

import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Single source for legacy API routes that are in a controlled deprecation window.
 */
@Component
public class DeprecatedApiRegistry {

    private static final ZonedDateTime DEFAULT_SUNSET_AT =
            ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, ZoneOffset.UTC);

    private final List<DeprecatedApiEndpoint> endpoints = List.of(
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/arbitrage/opportunities",
                    "/api/arbitrage/opportunities",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "arbitrage"));

    public List<DeprecatedApiEndpoint> endpoints() {
        return endpoints;
    }

    public Optional<DeprecatedApiEndpoint> find(HttpMethod method, String requestPath) {
        if (method == null || requestPath == null || requestPath.isBlank()) {
            return Optional.empty();
        }
        return endpoints.stream()
                .filter(endpoint -> endpoint.method().equals(method))
                .filter(endpoint -> endpoint.legacyPath().equals(requestPath))
                .findFirst();
    }
}
