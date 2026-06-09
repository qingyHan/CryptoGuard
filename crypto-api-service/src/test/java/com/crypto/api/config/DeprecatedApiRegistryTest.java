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
        assertTrue(registry.find(HttpMethod.GET, "/api/v2/market/price").isPresent());
        assertTrue(registry.find(HttpMethod.GET, "/api/v2/analysis/model/signals").isPresent());
        assertTrue(registry.find(HttpMethod.POST, "/api/v2/backtests/runs").isPresent());
        assertTrue(registry.find(HttpMethod.GET, "/api/v2/backtests/runs/1234567890abcdef1234567890abcdef").isPresent());
        assertTrue(registry.find(HttpMethod.GET, "/api/backtest/strategies").isPresent());
        assertTrue(registry.find(HttpMethod.GET, "/api/arbitrage/opportunities").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/market/price").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/analysis/model/signals").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/monitor/sources").isEmpty());
        assertTrue(registry.find(HttpMethod.GET, "/api/v2/monitor/sources").isEmpty());
        assertTrue(registry.find(HttpMethod.POST, "/api/cognition/chat").isEmpty());
        assertTrue(registry.find(HttpMethod.POST, "/api/v2/cognition/chat").isEmpty());
        assertTrue(registry.find(HttpMethod.POST, "/api/backtests/runs").isEmpty());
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

    @Test
    void marketEntriesShouldExposeSuccessorMetadata() {
        DeprecatedApiEndpoint price = registry.find(HttpMethod.GET, "/api/v2/market/price").orElseThrow();
        DeprecatedApiEndpoint kline = registry.find(HttpMethod.GET, "/api/v2/market/kline").orElseThrow();
        DeprecatedApiEndpoint list = registry.find(HttpMethod.GET, "/api/v2/market/list").orElseThrow();
        DeprecatedApiEndpoint overview = registry.find(HttpMethod.GET, "/api/v2/market/overview").orElseThrow();
        DeprecatedApiEndpoint spread = registry.find(HttpMethod.GET, "/api/v2/market/spread").orElseThrow();

        assertEquals("/api/market/price", price.targetPath());
        assertEquals("/api/market/kline", kline.targetPath());
        assertEquals("/api/market/list", list.targetPath());
        assertEquals("/api/market/overview", overview.targetPath());
        assertEquals("/api/market/spread", spread.targetPath());
        assertEquals("market", price.owner());
        assertEquals("replaced-by-unversioned-resource", price.reason());
    }

    @Test
    void analysisEntriesShouldExposeSuccessorMetadataAndMatchPathTemplates() {
        DeprecatedApiEndpoint signals = registry.find(HttpMethod.GET, "/api/v2/analysis/model/signals").orElseThrow();
        DeprecatedApiEndpoint promote = registry.find(HttpMethod.POST, "/api/v2/analysis/model/registry/promote").orElseThrow();
        DeprecatedApiEndpoint attribution = registry.find(HttpMethod.GET, "/api/v2/analysis/attribution/run-123").orElseThrow();

        assertEquals("/api/analysis/model/signals", signals.targetPath());
        assertEquals("/api/analysis/model/registry/promote", promote.targetPath());
        assertEquals("/api/analysis/attribution/{runId}", attribution.targetPath());
        assertEquals("analysis", signals.owner());
        assertEquals("analysis", promote.owner());
        assertEquals("analysis", attribution.owner());
        assertTrue(registry.find(HttpMethod.GET, "/api/analysis/attribution/run-123").isEmpty());
    }

    @Test
    void backtestEntriesShouldExposeSuccessorMetadataAndMatchPathTemplates() {
        DeprecatedApiEndpoint create = registry.find(HttpMethod.POST, "/api/v2/backtests/runs").orElseThrow();
        DeprecatedApiEndpoint detail = registry
                .find(HttpMethod.GET, "/api/v2/backtests/runs/1234567890abcdef1234567890abcdef")
                .orElseThrow();
        DeprecatedApiEndpoint trades = registry
                .find(HttpMethod.GET, "/api/v2/backtests/runs/1234567890abcdef1234567890abcdef/trades")
                .orElseThrow();
        DeprecatedApiEndpoint equity = registry
                .find(HttpMethod.GET, "/api/v2/backtests/runs/1234567890abcdef1234567890abcdef/equity")
                .orElseThrow();
        DeprecatedApiEndpoint macd = registry.find(HttpMethod.POST, "/api/backtest/macd").orElseThrow();
        DeprecatedApiEndpoint strategies = registry.find(HttpMethod.GET, "/api/backtest/strategies").orElseThrow();

        assertEquals("/api/backtests/runs", create.targetPath());
        assertEquals("/api/backtests/runs/{runId}", detail.targetPath());
        assertEquals("/api/backtests/runs/{runId}/trades", trades.targetPath());
        assertEquals("/api/backtests/runs/{runId}/equity", equity.targetPath());
        assertEquals("/api/backtests/runs", macd.targetPath());
        assertEquals("/api/backtests/strategies", strategies.targetPath());
        assertEquals("backtests", create.owner());
        assertTrue(registry.find(HttpMethod.GET, "/api/backtests/runs/1234567890abcdef1234567890abcdef").isEmpty());
    }
}
