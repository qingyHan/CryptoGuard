package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeprecatedApiRegistryTest {

    private final DeprecatedApiRegistry registry = new DeprecatedApiRegistry();

    @Test
    void findShouldMatchDeprecatedLegacyPathOnly() {
        assertTrue(registry.find(HttpMethod.GET, "/api/v2/arbitrage/opportunities").isPresent());
        assertTrue(registry.find(HttpMethod.GET, "/api/arbitrage/opportunities").isEmpty());
        assertTrue(registry.find(HttpMethod.POST, "/api/v2/arbitrage/opportunities").isEmpty());
    }

    @Test
    void arbitrageEntryShouldExposeSuccessorMetadata() {
        DeprecatedApiEndpoint endpoint = registry.find(HttpMethod.GET, "/api/v2/arbitrage/opportunities").orElseThrow();

        assertEquals("/api/arbitrage/opportunities", endpoint.targetPath());
        assertEquals("replaced-by-unversioned-resource", endpoint.reason());
        assertEquals("arbitrage", endpoint.owner());
        assertEquals("</api/arbitrage/opportunities>; rel=\"successor-version\"", endpoint.linkHeaderValue());
        assertEquals("Sat, 5 Sep 2026 00:00:00 GMT", endpoint.sunsetHeaderValue());
    }
}
