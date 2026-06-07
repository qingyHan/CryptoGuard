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
    void preHandleShouldLeaveStablePathUnmarked() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/arbitrage/opportunities");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertNull(response.getHeader("Deprecation"));
        assertNull(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
    }
}
