package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DeprecatedApiRegistry 测试。
 * <p>
 * 生产清单当前为空（无任何弃用端点）；机制本身用注入的合成清单独立验证，
 * 与"生产是否为空"解耦——这样下线基建保持有覆盖，而生产 API 表保持干净。
 * </p>
 */
class DeprecatedApiRegistryTest {

    private static final ZonedDateTime SUNSET =
            ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, ZoneOffset.UTC);

    @Test
    void productionRegistryHasNoDeprecatedEndpoints() {
        DeprecatedApiRegistry registry = new DeprecatedApiRegistry();

        assertTrue(registry.endpoints().isEmpty(), "生产环境当前不应有任何弃用端点");
        // 代表性抽查：旧单数回测端点、任何版本化别名都不应被登记
        assertTrue(registry.find(HttpMethod.POST, "/api/backtest/macd").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/backtest/strategies").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/v2/market/price").isEmpty());
        assertTrue(registry.find(HttpMethod.POST, "/api/backtests/runs").isEmpty());
    }

    @Test
    void registryShouldMatchInjectedEndpointExactlyAndByTemplate() {
        DeprecatedApiEndpoint templated = new DeprecatedApiEndpoint(
                HttpMethod.GET, "/api/legacy/runs/{runId}", "/api/canonical/runs/{runId}",
                SUNSET, "replaced-by-canonical-resource", "demo");
        DeprecatedApiRegistry registry = new DeprecatedApiRegistry(List.of(templated));

        // 精确匹配
        assertTrue(registry.find(HttpMethod.GET, "/api/legacy/runs/{runId}").isPresent());
        // 路径模板匹配（具体 id 命中 {runId}）
        DeprecatedApiEndpoint hit =
                registry.find(HttpMethod.GET, "/api/legacy/runs/abc123").orElseThrow();
        assertEquals("/api/canonical/runs/{runId}", hit.targetPath());
        assertEquals("demo", hit.owner());
        // 方法不匹配 / 未登记路径
        assertTrue(registry.find(HttpMethod.POST, "/api/legacy/runs/abc123").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/canonical/runs/abc123").isEmpty());
    }

    @Test
    void injectedEndpointExposesRfcCompliantHeaderValues() {
        DeprecatedApiEndpoint endpoint = new DeprecatedApiEndpoint(
                HttpMethod.GET, "/api/legacy/thing", "/api/things",
                SUNSET, "replaced-by-canonical-resource", "demo");

        // Sunset: RFC 1123 / IMF-fixdate（RFC 8594）
        assertEquals("Sat, 5 Sep 2026 00:00:00 GMT", endpoint.sunsetHeaderValue());
        // Link: rel="successor-version"（RFC 8288 / RFC 5829）
        assertEquals("</api/things>; rel=\"successor-version\"", endpoint.linkHeaderValue());
    }
}
