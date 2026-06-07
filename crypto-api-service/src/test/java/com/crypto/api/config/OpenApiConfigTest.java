package com.crypto.api.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiConfigTest {

    @Test
    void deprecatedCustomizerShouldMarkLegacyOperationOnly() {
        OpenAPI openAPI = new OpenAPI()
                .paths(new Paths()
                        .addPathItem("/api/v2/arbitrage/opportunities",
                                new PathItem().get(new Operation().description("Legacy arbitrage route")))
                        .addPathItem("/api/arbitrage/opportunities",
                                new PathItem().get(new Operation().description("Stable arbitrage route"))));
        OpenApiCustomizer customizer =
                new OpenApiConfig().deprecatedApiOpenApiCustomizer(new DeprecatedApiRegistry());

        customizer.customise(openAPI);

        Operation legacy = openAPI.getPaths()
                .get("/api/v2/arbitrage/opportunities")
                .getGet();
        Operation stable = openAPI.getPaths()
                .get("/api/arbitrage/opportunities")
                .getGet();

        assertTrue(legacy.getDeprecated());
        assertEquals("deprecated", legacy.getExtensions().get("x-api-status"));
        assertEquals("/api/arbitrage/opportunities", legacy.getExtensions().get("x-successor-path"));
        assertTrue(legacy.getDescription().contains("/api/arbitrage/opportunities"));
        assertFalse(Boolean.TRUE.equals(stable.getDeprecated()));
    }
}
