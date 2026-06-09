package com.crypto.api.config;

import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * API 速率限制拦截器（Redis 分布式版）
 * <p>
 * 基于 Redis INCR + EXPIRE 实现固定窗口限流，支持多 Pod 部署。
 * 按 (clientKey + endpointTier) 维度独立计数。
 * </p>
 *
 * <ul>
 *   <li>AUTH 端点 (/auth/login): configurable req/min per IP</li>
 *   <li>HEAVY 端点 (/backtest): configurable req/min per user</li>
 *   <li>GENERAL: configurable req/min per user/IP</li>
 * </ul>
 */
@Slf4j
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final int WINDOW_SECONDS = 60;

    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;
    private final int authLimit;
    private final int heavyLimit;
    private final int generalLimit;
    private final ConcurrentHashMap<String, LocalWindowCounter> localFallbackCounters = new ConcurrentHashMap<>();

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

    RateLimitInterceptor(ObjectMapper objectMapper, StringRedisTemplate redisTemplate) {
        this(objectMapper, redisTemplate, 10, 20, 120);
    }

    @Autowired
    public RateLimitInterceptor(ObjectMapper objectMapper,
            StringRedisTemplate redisTemplate,
            @Value("${crypto.rate-limit.auth-limit:20}") int authLimit,
            @Value("${crypto.rate-limit.heavy-limit:60}") int heavyLimit,
            @Value("${crypto.rate-limit.general-limit:600}") int generalLimit) {
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
        this.authLimit = Math.max(1, authLimit);
        this.heavyLimit = Math.max(1, heavyLimit);
        this.generalLimit = Math.max(1, generalLimit);
    }

    @Override
    @SuppressWarnings("null")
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
            Long result = redisTemplate.execute(RATE_LIMIT_SCRIPT,
                    List.of(redisKey), String.valueOf(WINDOW_SECONDS));
            count = result != null ? result : 0L;
        } catch (Exception e) {
            count = incrementLocalFallback(redisKey);
            log.warn("Redis rate-limit unavailable, using local fallback: key={}, count={}, reason={}",
                    redisKey, count, e.getMessage());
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

    /** [H-A6] 用 AntPathMatcher 显式匹配路径，避免 contains("/backtest") 误中
     *  /api/backtest/strategies 等只读端点；将来新增 @RateTier 注解可在此扩展。 */
    private static final org.springframework.util.AntPathMatcher PATH_MATCHER =
            new org.springframework.util.AntPathMatcher();
    private static final java.util.List<String> AUTH_PATTERNS = java.util.List.of(
            "/api/v2/auth/login", "/api/v2/auth/register", "/api/auth/login", "/api/auth/register");
    private static final java.util.List<String> HEAVY_PATTERNS = java.util.List.of(
            "/api/v2/backtests/runs", "/api/v2/backtests/runs/**",
            "/api/backtests/runs", "/api/backtests/runs/**",
            "/api/backtest/runs", "/api/backtest/runs/**",
            "/api/backtest/run", "/api/backtest/run/**",
            "/api/backtest/macd", "/api/backtest/rsi",
            "/api/replay/**",
            "/api/v2/replay/**");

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
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real;
        }
        return request.getRemoteAddr();
    }

    private boolean isSkipped(String uri) {
        return uri == null
                || uri.startsWith("/actuator")
                || uri.startsWith("/swagger-ui")
                || uri.startsWith("/v3/api-docs")
                || uri.startsWith("/ws")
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
        if (localFallbackCounters.size() < 1024) {
            return;
        }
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

    private record LocalWindowCounter(long windowExpiresAtMs, AtomicLong count) {
    }
}
