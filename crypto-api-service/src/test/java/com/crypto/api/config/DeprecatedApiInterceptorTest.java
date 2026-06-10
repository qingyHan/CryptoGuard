package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DeprecatedApiInterceptor 测试。
 * <p>
 * 用注入的合成弃用清单验证拦截器会注入符合规范的 Deprecation / Sunset(RFC 8594) /
 * Link(RFC 8288) 头；并验证当生产清单为空时拦截器对任何请求都不做标记（no-op）。
 * </p>
 */
class DeprecatedApiInterceptorTest {

    private static final ZonedDateTime SUNSET =
            ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, ZoneOffset.UTC);

    private DeprecatedApiInterceptor interceptorWith(DeprecatedApiEndpoint... endpoints) {
        return new DeprecatedApiInterceptor(new DeprecatedApiRegistry(List.of(endpoints)));
    }

    @Test
    void preHandleShouldAddStandardsCompliantDeprecationHeaders() {
        DeprecatedApiEndpoint endpoint = new DeprecatedApiEndpoint(
                HttpMethod.GET, "/api/legacy/thing", "/api/things",
                SUNSET, "replaced-by-canonical-resource", "demo");
        DeprecatedApiInterceptor interceptor = interceptorWith(endpoint);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/legacy/thing");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("Sat, 5 Sep 2026 00:00:00 GMT", response.getHeader("Sunset"));
        assertEquals("</api/things>; rel=\"successor-version\"", response.getHeader("Link"));
        assertEquals("replaced-by-canonical-resource", response.getHeader("X-API-Deprecated-Reason"));
        assertEquals("/api/things", response.getHeader("X-API-Successor"));
        assertEquals(true, request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
        assertEquals("/api/things", request.getAttribute(DeprecatedApiInterceptor.ATTR_TARGET_PATH));
        assertEquals("demo", request.getAttribute(DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN));
        assertTrue(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_ENDPOINT) instanceof DeprecatedApiEndpoint);
    }

    @Test
    void preHandleShouldMatchPathTemplateAndExposeSuccessorTemplate() {
        DeprecatedApiEndpoint endpoint = new DeprecatedApiEndpoint(
                HttpMethod.GET, "/api/legacy/runs/{runId}", "/api/canonical/runs/{runId}",
                SUNSET, "replaced-by-canonical-resource", "demo");
        DeprecatedApiInterceptor interceptor = interceptorWith(endpoint);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/legacy/runs/abc123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertEquals("true", response.getHeader("Deprecation"));
        assertEquals("/api/canonical/runs/{runId}", response.getHeader("X-API-Successor"));
    }

    @Test
    void preHandleShouldLeaveUnregisteredPathUnmarked() {
        DeprecatedApiInterceptor interceptor = interceptorWith(new DeprecatedApiEndpoint(
                HttpMethod.GET, "/api/legacy/thing", "/api/things",
                SUNSET, "replaced-by-canonical-resource", "demo"));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/things");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertNull(response.getHeader("Deprecation"));
        assertNull(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
    }

    @Test
    void emptyProductionRegistryMarksNothing() {
        // 生产清单为空：任何请求都不应被标记弃用
        DeprecatedApiInterceptor interceptor = new DeprecatedApiInterceptor(new DeprecatedApiRegistry());

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/backtests/runs");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));

        assertNull(response.getHeader("Deprecation"));
        assertNull(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
    }
}
