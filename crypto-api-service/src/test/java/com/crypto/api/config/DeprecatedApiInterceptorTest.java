package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeprecatedApiInterceptorTest {

    private final DeprecatedApiInterceptor interceptor =
            new DeprecatedApiInterceptor(new DeprecatedApiRegistry());

    @Test
    void preHandleShouldAddDeprecationHeadersForLegacyPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v2/arbitrage/opportunities");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("Sat, 5 Sep 2026 00:00:00 GMT", response.getHeader("Sunset"));
        assertEquals("</api/arbitrage/opportunities>; rel=\"successor-version\"", response.getHeader("Link"));
        assertEquals("replaced-by-unversioned-resource", response.getHeader("X-API-Deprecated-Reason"));
        assertEquals("/api/arbitrage/opportunities", response.getHeader("X-API-Successor"));
        assertEquals(true, request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
        assertEquals("/api/arbitrage/opportunities", request.getAttribute(DeprecatedApiInterceptor.ATTR_TARGET_PATH));
        assertEquals("arbitrage", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
        assertTrue(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_ENDPOINT) instanceof DeprecatedApiEndpoint);
    }

    @Test
    void preHandleShouldAddDeprecationHeadersForLegacyMarketPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v2/market/price");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("</api/market/price>; rel=\"successor-version\"", response.getHeader("Link"));
        assertEquals("/api/market/price", response.getHeader("X-API-Successor"));
        assertEquals("/api/market/price", request.getAttribute(DeprecatedApiInterceptor.ATTR_TARGET_PATH));
        assertEquals("market", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
    }

    @Test
    void preHandleShouldAddDeprecationHeadersForLegacyAnalysisTemplatePath() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v2/analysis/attribution/run-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("</api/analysis/attribution/{runId}>; rel=\"successor-version\"", response.getHeader("Link"));
        assertEquals("/api/analysis/attribution/{runId}", response.getHeader("X-API-Successor"));
        assertEquals("/api/analysis/attribution/{runId}", request.getAttribute(DeprecatedApiInterceptor.ATTR_TARGET_PATH));
        assertEquals("analysis", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
    }

    @Test
    void preHandleShouldAddDeprecationHeadersForLegacyAnalysisPostPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v2/analysis/model/registry/promote");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("/api/analysis/model/registry/promote", response.getHeader("X-API-Successor"));
        assertEquals("analysis", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
    }

    @Test
    void preHandleShouldAddDeprecationHeadersForLegacyBacktestsTemplatePath() {
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET",
                "/api/v2/backtests/runs/1234567890abcdef1234567890abcdef/trades");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals(
                "</api/backtests/runs/{runId}/trades>; rel=\"successor-version\"",
                response.getHeader("Link"));
        assertEquals("/api/backtests/runs/{runId}/trades", response.getHeader("X-API-Successor"));
        assertEquals("backtests", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
    }

    @Test
    void preHandleShouldAddDeprecationHeadersForLegacyBacktestStrategyPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/backtest/strategies");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("/api/backtests/strategies", response.getHeader("X-API-Successor"));
        assertEquals("backtests", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
    }

    @Test
    void preHandleShouldLeaveStablePathUnmarked() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/arbitrage/opportunities");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertNull(response.getHeader("Deprecation"));
        assertNull(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
    }
}
