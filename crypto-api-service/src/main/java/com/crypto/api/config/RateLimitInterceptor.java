package com.crypto.api.config;

import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.Map;

/**
 * API 速率限制拦截器（Redis 分布式版）
 * <p>
 * 基于 Redis INCR + EXPIRE 实现固定窗口限流，支持多 Pod 部署。
 * 按 (clientKey + endpointTier) 维度独立计数。
 * </p>
 *
 * <ul>
 *   <li>AUTH 端点 (/auth/login): 10 req/min per IP</li>
 *   <li>HEAVY 端点 (/backtest):  20 req/min per user</li>
 *   <li>GENERAL:                 120 req/min per user/IP</li>
 * </ul>
 */
@Slf4j
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final int AUTH_LIMIT = 10;
    private static final int HEAVY_LIMIT = 20;
    private static final int GENERAL_LIMIT = 600;
    private static final int WINDOW_SECONDS = 60;

    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;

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

    public RateLimitInterceptor(ObjectMapper objectMapper, StringRedisTemplate redisTemplate) {
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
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
        String clientKey = resolveClientKey(request, tier);
        String redisKey = "rate_limit:" + tier.name() + ":" + clientKey;

        long count;
        try {
            Long result = redisTemplate.execute(RATE_LIMIT_SCRIPT,
                    List.of(redisKey), String.valueOf(WINDOW_SECONDS));
            count = result != null ? result : 0L;
        } catch (Exception e) {
            // Redis 不可用时放行，避免限流组件成为单点故障
            log.warn("Redis rate-limit unavailable, allowing request: {}", e.getMessage());
            return true;
        }

        if (count > tier.limit) {
            log.warn("Rate limit exceeded: key={}, tier={}, count={}", clientKey, tier, count);
            writeRateLimitResponse(response, tier);
            return false;
        }

        // Expose remaining quota in response headers
        response.setIntHeader("X-RateLimit-Limit", tier.limit);
        response.setIntHeader("X-RateLimit-Remaining", Math.max(0, tier.limit - (int) count));
        return true;
    }

    // ─── helpers ─────────────────────────────────────────────
    private enum Tier {
        AUTH(AUTH_LIMIT),
        HEAVY(HEAVY_LIMIT),
        GENERAL(GENERAL_LIMIT);

        final int limit;
        Tier(int limit) { this.limit = limit; }
    }

    private Tier classifyTier(String uri) {
        if (uri.contains("/auth/login") || uri.contains("/auth/register")) {
            return Tier.AUTH;
        }
        if (uri.contains("/backtest")) {
            return Tier.HEAVY;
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
                || uri.startsWith("/error")
                || uri.startsWith("/api/market")
                || uri.startsWith("/api/monitor")
                || uri.startsWith("/api/v2/market")
                || uri.startsWith("/api/v2/monitor");
    }

    private void writeRateLimitResponse(HttpServletResponse response, Tier tier) throws Exception {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Retry-After", "60");
        Map<String, Object> body = Map.of(
                "code", 429,
                "message", "请求过于频繁，请稍后再试 (限制: " + tier.limit + " 次/分钟)",
                "tier", tier.name()
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
