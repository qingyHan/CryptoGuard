package com.crypto.api.config;

import com.crypto.api.security.CurrentUserContext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * API 速率限制拦截器（Redis 分布式版）
 * <p>
 * 基于 Redis INCR + EXPIRE 实现固定窗口限流，支持多 Pod 部署。
 * 按 (clientKey + endpointTier) 维度独立计数。
 * </p>
 *
 * <ul>
 * <li>AUTH 端点 (/auth/login): configurable req/min per IP</li>
 * <li>HEAVY 端点 (/backtest): configurable req/min per user</li>
 * <li>GENERAL: configurable req/min per user/IP</li>
 * </ul>
 */
@Slf4j
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final int WINDOW_SECONDS = 60;

    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;
    private final ClientIpResolver clientIpResolver;
    private final int authLimit;
    private final int heavyLimit;
    private final int generalLimit;
    private final boolean failClosedOnRedisError;
    @Nullable
    private final Counter localFallbackRequests;
    @Nullable
    private final Counter backendUnavailableRequests;
    private final ConcurrentHashMap<String, LocalWindowCounter> localFallbackCounters = new ConcurrentHashMap<>();

    /**
     * 共享计数器失败后，这段时间内不再访问 Redis，直接按不可用处理（GENERAL 用本地计数，
     * AUTH/HEAVY 照旧拒绝）；此前每个请求都要先等满 Redis 命令超时。
     */
    static final long REDIS_BACKOFF_MS = 15_000L;
    private LongSupplier clock = System::currentTimeMillis;
    private volatile long redisUnavailableUntil;

    /**
     * Lua 脚本：原子 INCR + TTL 设置（仅首次设置过期时间）。
     * <p>返回当前计数值。</p>
     */
    private static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT;
    static {
        RATE_LIMIT_SCRIPT = new DefaultRedisScript<>();
        RATE_LIMIT_SCRIPT.setScriptText(
            "local current = redis.call('INCR', KEYS[1]) " +
            "if current == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end " +
            "return current"
        );
        RATE_LIMIT_SCRIPT.setResultType(Long.class);
    }

    RateLimitInterceptor(ObjectMapper objectMapper, StringRedisTemplate redisTemplate, MeterRegistry meterRegistry) {
        this(objectMapper, redisTemplate, ClientIpResolver.withDefaultTrustedProxies(), meterRegistry, 10, 20, 120, true);
    }

    @Autowired
    public RateLimitInterceptor(ObjectMapper objectMapper,
            StringRedisTemplate redisTemplate,
            ClientIpResolver clientIpResolver,
            @Nullable MeterRegistry meterRegistry,
            @Value("${crypto.rate-limit.auth-limit:20}") int authLimit,
            @Value("${crypto.rate-limit.heavy-limit:60}") int heavyLimit,
            @Value("${crypto.rate-limit.general-limit:600}") int generalLimit,
            @Value("${crypto.rate-limit.fail-closed-on-redis-error:true}") boolean failClosedOnRedisError) {
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
        this.clientIpResolver = clientIpResolver;
        this.authLimit = Math.max(1, authLimit);
        this.heavyLimit = Math.max(1, heavyLimit);
        this.generalLimit = Math.max(1, generalLimit);
        this.failClosedOnRedisError = failClosedOnRedisError;
        this.localFallbackRequests = degradedRequestCounter(meterRegistry, "local_fallback");
        this.backendUnavailableRequests = degradedRequestCounter(meterRegistry, "backend_unavailable");
    }

    @Nullable
    private static Counter degradedRequestCounter(@Nullable MeterRegistry meterRegistry, String outcome) {
        if (meterRegistry == null) {
            return null;
        }
        return Counter.builder("api.rate.limit.degraded.requests")
                .tag("outcome", outcome)
                .description("共享限流计数器不可用时改用本地计数或因后端不可用而拒绝的请求数")
                .register(meterRegistry);
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) throws Exception {
        String uri = request.getRequestURI();
        if (isSkipped(uri)) {
            return true;
        }

        Tier tier = classifyTier(uri);
        int limit = limitFor(tier);
        String clientKey = resolveClientKey(request, tier);
        String redisKey = "rate_limit:" + tier.name() + ":" + clientKey;

        long count;
        try {
            if (clock.getAsLong() < redisUnavailableUntil) {
                throw new IllegalStateException("rate_limit_counter_backing_off");
            }
            Long result;
            try {
                result = redisTemplate.execute(RATE_LIMIT_SCRIPT,
                        List.of(redisKey), String.valueOf(WINDOW_SECONDS));
            } catch (RuntimeException e) {
                redisUnavailableUntil = clock.getAsLong() + REDIS_BACKOFF_MS;
                throw e;
            }
            if (result == null) {
                throw new IllegalStateException("rate_limit_counter_unavailable");
            }
            count = result;
        } catch (Exception e) {
            // AUTH 与 HEAVY 端点保护凭据和高成本请求。进程内降级无法跨 Pod
            // 强制执行统一限额，因此共享计数器异常时拒绝请求。
            if (tier != Tier.GENERAL && failClosedOnRedisError) {
                if (backendUnavailableRequests != null) {
                    backendUnavailableRequests.increment();
                }
                log.error("Redis rate-limit unavailable for protected tier: tier={}, reason={}",
                        tier, e.getClass().getSimpleName());
                writeRateLimitBackendUnavailable(response, tier);
                return false;
            }
            count = incrementLocalFallback(redisKey);
            if (localFallbackRequests != null) {
                localFallbackRequests.increment();
            }
            log.warn("Redis rate-limit unavailable, using local fallback: tier={}, count={}, reason={}",
                    tier, count, e.getClass().getSimpleName());
        }

        if (count > limit) {
            log.warn("Rate limit exceeded: key={}, tier={}, count={}", clientKey, tier, count);
            writeRateLimitResponse(response, tier, limit);
            return false;
        }

        // Expose remaining quota in response headers
        response.setIntHeader("X-RateLimit-Limit", limit);
        response.setIntHeader("X-RateLimit-Remaining", Math.max(0, limit - (int) count));
        return true;
    }

    // ─── helpers ─────────────────────────────────────────────
    private enum Tier {
        AUTH,
        HEAVY,
        GENERAL
    }

    private int limitFor(Tier tier) {
        return switch (tier) {
            case AUTH -> authLimit;
            case HEAVY -> heavyLimit;
            case GENERAL -> generalLimit;
        };
    }

    /** 用 AntPathMatcher 显式匹配路径，避免 contains("/backtest") 误中
     * /api/backtests/strategies 等只读端点；将来新增 @RateTier 注解可在此扩展。 */
    private static final AntPathMatcher PATH_MATCHER =
            new AntPathMatcher();
    private static final java.util.List<String> AUTH_PATTERNS = java.util.List.of(
            "/api/auth/login", "/api/auth/register", "/api/auth/refresh");
    private static final java.util.List<String> HEAVY_PATTERNS = java.util.List.of(
            "/api/backtests/runs", "/api/backtests/runs/**",
            // 只有提交任务属 HEAVY；GET/DELETE /jobs/{id} 是轮询与取消
            "/api/backtests/jobs",
            "/api/replay/**", "/api/cognition/chat/stream",
            // 调用大模型或跑重查询的认知端点
            "/api/cognition/cep/**", "/api/cognition/ops/diagnose", "/api/cognition/scaling/suggestions",
            // 策略预览按区间回放 K 线
            "/api/strategies/preview");

    private Tier classifyTier(String uri) {
        for (String p : AUTH_PATTERNS) {
            if (PATH_MATCHER.match(p, uri)) return Tier.AUTH;
        }
        for (String p : HEAVY_PATTERNS) {
            if (PATH_MATCHER.match(p, uri)) return Tier.HEAVY;
        }
        return Tier.GENERAL;
    }

    private String resolveClientKey(HttpServletRequest request, Tier tier) {
        // For AUTH tier, always use IP (user is not authenticated yet)
        if (tier == Tier.AUTH) {
            return resolveClientIp(request);
        }
        // For authenticated endpoints, prefer userId
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId != null) {
            return "user:" + userId;
        }
        return "ip:" + resolveClientIp(request);
    }

    private String resolveClientIp(HttpServletRequest request) {
        // 经 ClientIpResolver 应用可信代理边界，防 XFF 伪造绕过限流
        return clientIpResolver.resolve(request);
    }

    private boolean isSkipped(String uri) {
        return uri == null
                || uri.startsWith("/actuator")
                || uri.startsWith("/swagger-ui")
                || uri.startsWith("/v3/api-docs")
                || uri.startsWith("/error");
    }

    private long incrementLocalFallback(String key) {
        long now = System.currentTimeMillis();
        LocalWindowCounter counter = localFallbackCounters.compute(key, (ignored, existing) -> {
            if (existing == null || now >= existing.windowExpiresAtMs()) {
                return new LocalWindowCounter(now + WINDOW_SECONDS * 1000L, new AtomicLong(1L));
            }
            existing.count().incrementAndGet();
            return existing;
        });
        cleanupExpiredLocalFallbackCounters(now);
        return counter == null ? 1L : counter.count().get();
    }

    private void cleanupExpiredLocalFallbackCounters(long now) {
        localFallbackCounters.entrySet().removeIf(entry -> now >= entry.getValue().windowExpiresAtMs());
    }

    private void writeRateLimitResponse(HttpServletResponse response, Tier tier, int limit) throws Exception {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Retry-After", "60");
        Map<String, Object> body = Map.of(
                "code", 429,
                "message", "请求过于频繁，请稍后再试 (限制: " + limit + " 次/分钟)",
                "tier", tier.name()
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    private void writeRateLimitBackendUnavailable(HttpServletResponse response, Tier tier) throws Exception {
        response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Retry-After", "5");
        objectMapper.writeValue(response.getOutputStream(), Map.of(
                "code", HttpStatus.SERVICE_UNAVAILABLE.value(),
                "message", "限流服务暂不可用，请稍后重试",
                "tier", tier.name(),
                "error", "rate_limit_backend_unavailable"));
    }

    private record LocalWindowCounter(long windowExpiresAtMs, AtomicLong count) {
    }
}
