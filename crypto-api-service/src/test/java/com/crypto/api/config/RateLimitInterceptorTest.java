package com.crypto.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.test.util.ReflectionTestUtils;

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
    private final PrometheusMeterRegistry metrics = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

    /** In-memory counter that simulates Redis INCR per key */
    private final Map<String, Long> fakeRedisCounters = new HashMap<>();

    @BeforeEach
    void setUp() {
        fakeRedisCounters.clear();
        redisTemplate = mock(StringRedisTemplate.class);

        // Simulate the Lua INCR script: increment key counter each call
        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                ArgumentMatchers.<List<String>>any(),
                any(String.class)))
                .thenAnswer(invocation -> {
                    List<String> keys = invocation.getArgument(1);
                    String key = keys.get(0);
                    return fakeRedisCounters.merge(key, 1L, Long::sum);
                });

        interceptor = new RateLimitInterceptor(new ObjectMapper(), redisTemplate, metrics);
    }

    @AfterEach
    void closeMetrics() {
        metrics.close();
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
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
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
        assertDegradedRequestCounts(0, 0);
    }

    @Test
    void shouldClassifyRefreshEndpointAsAuthTier() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/refresh");
        request.setRemoteAddr("198.51.100.21");

        for (int i = 0; i < 10; i++) {
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(429, response.getStatus());
        assertTrue(response.getContentAsString().contains("AUTH"));
    }

    @Test
    void shouldBlockHeavyEndpointAfterLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/backtests/runs");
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
    void shouldClassifyBacktestJobSubmitAsHeavyButNotItsPolling() throws Exception {
        // FR-13：提交任务与同步运行同属 HEAVY；按 2 秒轮询任务状态不能被 HEAVY 的每分钟 20 次挡住
        MockHttpServletRequest submit = new MockHttpServletRequest("POST", "/api/backtests/jobs");
        submit.setRemoteAddr("10.0.0.21");
        for (int i = 0; i < 20; i++) {
            assertTrue(interceptor.preHandle(submit, new MockHttpServletResponse(), new Object()));
        }
        MockHttpServletResponse limited = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(submit, limited, new Object()));
        assertEquals(429, limited.getStatus());

        MockHttpServletRequest poll = new MockHttpServletRequest("GET", "/api/backtests/jobs/0123456789abcdef0123456789abcdef");
        poll.setRemoteAddr("10.0.0.22");
        for (int i = 0; i < 30; i++) {
            assertTrue(interceptor.preHandle(poll, new MockHttpServletResponse(), new Object()));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/api/cognition/cep/compile", "/api/cognition/cep/dryrun",
            "/api/cognition/ops/diagnose", "/api/cognition/scaling/suggestions", "/api/strategies/preview"})
    void shouldClassifyLlmCostEndpointsAsHeavy(String path) throws Exception {
        // N-11：这些端点会调用大模型或跑重查询，此前只受普通限流
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr("10.0.1." + Math.abs(path.hashCode() % 200));
        for (int i = 0; i < 20; i++) {
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(429, response.getStatus());
    }

    @Test
    void shouldClassifyCognitionStreamAsHeavyEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/cognition/chat/stream");
        request.setRemoteAddr("10.0.0.8");

        for (int i = 0; i < 20; i++) {
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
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

    @Test
    void shouldAllowFirstGeneralRequestWhenRedisReturnsNoCount() throws Exception {
        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                ArgumentMatchers.<List<String>>any(),
                any(String.class)))
                .thenReturn(null);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/market/price");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Should allow the first request but keep local protection active.
        boolean allowed = interceptor.preHandle(request, response, new Object());
        assertTrue(allowed);
        assertDegradedRequestCounts(1, 0);
    }

    @Test
    void redisOutageIsNotWaitedOnByEveryRequest() throws Exception {
        // N-10：此前 Redis 不可用时每个请求都先等满 Redis 命令超时（实测约 3 s）再走本地降级或拒绝
        long[] now = {5_000_000L};
        ReflectionTestUtils.setField(interceptor, "clock", (java.util.function.LongSupplier) () -> now[0]);
        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                ArgumentMatchers.<List<String>>any(),
                any(String.class)))
                .thenThrow(new RuntimeException("Redis connection refused"))
                .thenReturn(1L);

        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/market/price");
            request.setRemoteAddr("127.0.0.1");
            MockHttpServletResponse response = new MockHttpServletResponse();
            assertTrue(interceptor.preHandle(request, response, new Object()), "GENERAL 仍按本地计数放行");
            assertEquals(String.valueOf(120 - (i + 1)), response.getHeader("X-RateLimit-Remaining"));
        }
        MockHttpServletRequest login = new MockHttpServletRequest("POST", "/api/auth/login");
        login.setRemoteAddr("203.0.113.10");
        MockHttpServletResponse refused = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(login, refused, new Object()));
        assertEquals(503, refused.getStatus(), "受保护层级照旧 fail-closed");
        assertDegradedRequestCounts(3, 1);
        verify(redisTemplate, times(1)).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                ArgumentMatchers.<List<String>>any(),
                any(String.class));

        now[0] += RateLimitInterceptor.REDIS_BACKOFF_MS + 1;
        MockHttpServletRequest later = new MockHttpServletRequest("GET", "/api/market/price");
        later.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse recovered = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(later, recovered, new Object()));
        assertEquals("119", recovered.getHeader("X-RateLimit-Remaining"));
        assertDegradedRequestCounts(3, 1);
        verify(redisTemplate, times(2)).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                ArgumentMatchers.<List<String>>any(),
                any(String.class));
    }

    @Test
    void shouldFailClosedForAuthWhenRedisDown() throws Exception {
        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                ArgumentMatchers.<List<String>>any(),
                any(String.class)))
                .thenThrow(new RuntimeException("Redis connection refused"));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("203.0.113.10");

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("rate_limit_backend_unavailable"));
        assertDegradedRequestCounts(0, 1);
    }

    private void assertDegradedRequestCounts(int localFallback, int backendUnavailable) {
        Set<String> samples = metrics.scrape().lines()
                .filter(line -> line.startsWith("api_rate_limit_degraded_requests_total{"))
                .collect(Collectors.toSet());
        assertEquals(Set.of(
                "api_rate_limit_degraded_requests_total{outcome=\"local_fallback\"} " + localFallback + ".0",
                "api_rate_limit_degraded_requests_total{outcome=\"backend_unavailable\"} " + backendUnavailable + ".0"
        ), samples);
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
    void shouldRateLimitWebSocketHandshakeEndpoints() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/market");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals("120", response.getHeader("X-RateLimit-Limit"));
        assertEquals("119", response.getHeader("X-RateLimit-Remaining"));
    }

    @Test
    void shouldUseXForwardedForHeader() throws Exception {
        MockHttpServletRequest request1 = new MockHttpServletRequest("POST", "/api/auth/login");
        request1.setRemoteAddr("10.0.0.1");
        request1.addHeader("X-Forwarded-For", "203.0.113.50, 10.0.0.1");

        MockHttpServletRequest request2 = new MockHttpServletRequest("POST", "/api/auth/login");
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
        MockHttpServletRequest authReq = new MockHttpServletRequest("POST", "/api/auth/login");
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
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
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

    /**
     * 直连（remoteAddr 非可信代理）时伪造的 X-Forwarded-For 必须被忽略，
     * 否则攻击者每次换一个假 XFF 即可无限绕过基于 IP 的 AUTH 限流。
     * 这里 remoteAddr 固定为同一个公网 IP，但每次带不同伪造 XFF——限流必须按 remoteAddr 计数并最终触发。
     */
    @Test
    void spoofedXffOnDirectConnection_doesNotBypassRateLimit() throws Exception {
        String attackerIp = "203.0.113.77"; // 公网、非可信代理
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
            req.setRemoteAddr(attackerIp);
            req.addHeader("X-Forwarded-For", "10.1.1." + i); // 每次伪造不同 XFF
            assertTrue(interceptor.preHandle(req, new MockHttpServletResponse(), new Object()),
                    "request " + i + " within limit");
        }
        // 第 11 次仍是同一 remoteAddr：尽管 XFF 又换了一个，必须被限流拦截
        MockHttpServletRequest blocked = new MockHttpServletRequest("POST", "/api/auth/login");
        blocked.setRemoteAddr(attackerIp);
        blocked.addHeader("X-Forwarded-For", "10.9.9.9");
        assertFalse(interceptor.preHandle(blocked, new MockHttpServletResponse(), new Object()),
                "spoofed XFF must not reset the per-IP counter");
    }
}
