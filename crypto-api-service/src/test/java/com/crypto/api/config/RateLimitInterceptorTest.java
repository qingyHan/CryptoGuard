package com.crypto.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for RateLimitInterceptor (Redis-backed).
 * Uses a fake Redis counter (via Mockito) to validate tier classification,
 * rate limiting behavior, and Redis-down fallback.
 */
class RateLimitInterceptorTest {

    private RateLimitInterceptor interceptor;
    private StringRedisTemplate redisTemplate;

    /** In-memory counter that simulates Redis INCR per key */
    private final Map<String, Long> fakeRedisCounters = new HashMap<>();

    @BeforeEach
    @SuppressWarnings({"unchecked", "null"})
    void setUp() {
        fakeRedisCounters.clear();
        redisTemplate = mock(StringRedisTemplate.class);

        // Simulate the Lua INCR script: increment key counter each call
        when(redisTemplate.execute(any(RedisScript.class), any(List.class), any(String.class)))
                .thenAnswer(invocation -> {
                    List<String> keys = invocation.getArgument(1);
                    String key = keys.get(0);
                    return fakeRedisCounters.merge(key, 1L, Long::sum);
                });

        interceptor = new RateLimitInterceptor(new ObjectMapper(), redisTemplate);
    }

    @Test
    void shouldAllowRequestsBelowLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/market/price");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, new Object());

        assertTrue(allowed);
        assertEquals("120", response.getHeader("X-RateLimit-Limit"));
        assertEquals("119", response.getHeader("X-RateLimit-Remaining"));
    }

    @Test
    void shouldBlockAuthEndpointAfterLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v2/auth/login");
        request.setRemoteAddr("192.168.1.1");
        MockHttpServletResponse response;

        // Send 10 requests — should all pass
        for (int i = 0; i < 10; i++) {
            response = new MockHttpServletResponse();
            boolean allowed = interceptor.preHandle(request, response, new Object());
            assertTrue(allowed, "Request " + (i + 1) + " should be allowed");
        }

        // 11th request — should be blocked
        response = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request, response, new Object());
        assertFalse(allowed);
        assertEquals(429, response.getStatus());
        assertEquals("60", response.getHeader("Retry-After"));
    }

    @Test
    void shouldBlockHeavyEndpointAfterLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/backtest/run");
        request.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse response;

        for (int i = 0; i < 20; i++) {
            response = new MockHttpServletResponse();
            assertTrue(interceptor.preHandle(request, response, new Object()));
        }

        response = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request, response, new Object());
        assertFalse(allowed);
        assertEquals(429, response.getStatus());
    }

    @Test
    void shouldClassifyUnversionedBacktestsRunsAsHeavyEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/backtests/runs");
        request.setRemoteAddr("10.0.0.2");
        MockHttpServletResponse response;

        for (int i = 0; i < 20; i++) {
            response = new MockHttpServletResponse();
            assertTrue(interceptor.preHandle(request, response, new Object()));
        }

        response = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request, response, new Object());
        assertFalse(allowed);
        assertEquals(429, response.getStatus());
    }

    @SuppressWarnings({"unchecked", "null"})
    @Test
    void shouldAllowFirstGeneralRequestWhenRedisDown() throws Exception {
        // Simulate Redis failure
        when(redisTemplate.execute(any(RedisScript.class), any(List.class), any(String.class)))
                .thenThrow(new RuntimeException("Redis connection refused"));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/market/price");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Should allow the first request but keep local protection active.
        boolean allowed = interceptor.preHandle(request, response, new Object());
        assertTrue(allowed);
    }

    @SuppressWarnings({"unchecked", "null"})
    @Test
    void shouldUseLocalFallbackLimitWhenRedisDown() throws Exception {
        when(redisTemplate.execute(any(RedisScript.class), any(List.class), any(String.class)))
                .thenThrow(new RuntimeException("Redis connection refused"));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v2/auth/login");
        request.setRemoteAddr("203.0.113.10");

        for (int i = 0; i < 10; i++) {
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(429, response.getStatus());
    }

    @Test
    void shouldSkipActuatorEndpoints() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, new Object());
        assertTrue(allowed);
        assertNull(response.getHeader("X-RateLimit-Limit"));
    }

    @Test
    void shouldSkipWebSocketEndpoints() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/market");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertNull(response.getHeader("X-RateLimit-Limit"));
    }

    @Test
    void shouldUseXForwardedForHeader() throws Exception {
        MockHttpServletRequest request1 = new MockHttpServletRequest("POST", "/api/v2/auth/login");
        request1.setRemoteAddr("10.0.0.1");
        request1.addHeader("X-Forwarded-For", "203.0.113.50, 10.0.0.1");

        MockHttpServletRequest request2 = new MockHttpServletRequest("POST", "/api/v2/auth/login");
        request2.setRemoteAddr("10.0.0.1");
        request2.addHeader("X-Forwarded-For", "198.51.100.99");

        // Exhaust limit with first IP
        for (int i = 0; i < 10; i++) {
            interceptor.preHandle(request1, new MockHttpServletResponse(), new Object());
        }
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request1, resp1, new Object()));

        // Different IP via X-Forwarded-For should still be allowed
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(request2, resp2, new Object()));
    }

    @Test
    void shouldIsolateTierCounters() throws Exception {
        // Exhaust AUTH limit
        MockHttpServletRequest authReq = new MockHttpServletRequest("POST", "/api/v2/auth/login");
        authReq.setRemoteAddr("192.168.1.1");
        for (int i = 0; i < 10; i++) {
            interceptor.preHandle(authReq, new MockHttpServletResponse(), new Object());
        }
        MockHttpServletResponse authResp = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(authReq, authResp, new Object()));

        // GENERAL endpoint from same IP should still be allowed (separate counter)
        MockHttpServletRequest generalReq = new MockHttpServletRequest("GET", "/api/market/price");
        generalReq.setRemoteAddr("192.168.1.1");
        MockHttpServletResponse generalResp = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(generalReq, generalResp, new Object()));
    }

    @Test
    void shouldReturnJsonErrorBody() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v2/auth/login");
        request.setRemoteAddr("10.0.0.2");

        for (int i = 0; i < 11; i++) {
            interceptor.preHandle(request, new MockHttpServletResponse(), new Object());
        }

        MockHttpServletResponse response = new MockHttpServletResponse();
        interceptor.preHandle(request, response, new Object());

        assertEquals("application/json", response.getContentType());
        String body = response.getContentAsString();
        assertTrue(body.contains("429"));
        assertTrue(body.contains("AUTH"));
    }
}
