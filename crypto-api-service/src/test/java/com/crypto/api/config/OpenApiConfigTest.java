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
        // 生产弃用清单当前为空；用注入的合成清单验证 customizer 正确标注 deprecated。
        java.time.ZonedDateTime sunset =
                java.time.ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, java.time.ZoneOffset.UTC);
        DeprecatedApiRegistry registry = new DeprecatedApiRegistry(java.util.List.of(
                new DeprecatedApiEndpoint(org.springframework.http.HttpMethod.GET,
                        "/api/legacy/thing", "/api/things",
                        sunset, "replaced-by-canonical-resource", "demo")));

        OpenAPI openAPI = new OpenAPI()
                .paths(new Paths()
                        .addPathItem("/api/legacy/thing",
                                new PathItem().get(new Operation().description("Legacy route")))
                        .addPathItem("/api/things",
                                new PathItem().get(new Operation().description("Canonical route"))));
        OpenApiCustomizer customizer = new OpenApiConfig().deprecatedApiOpenApiCustomizer(registry);

        customizer.customise(openAPI);

        Operation legacy = openAPI.getPaths().get("/api/legacy/thing").getGet();
        Operation stable = openAPI.getPaths().get("/api/things").getGet();

        assertTrue(legacy.getDeprecated());
        assertEquals("deprecated", legacy.getExtensions().get("x-api-status"));
        assertEquals("/api/things", legacy.getExtensions().get("x-successor-path"));
        assertTrue(legacy.getDescription().contains("/api/things"));
        assertFalse(Boolean.TRUE.equals(stable.getDeprecated()));
    }
}
