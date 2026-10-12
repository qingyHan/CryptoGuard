package com.crypto.api.config;

import com.crypto.api.entity.ApiAuditLog;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.utils.DateTimeUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;

/**
 * API 审计日志拦截器
 * <p>使用 {@link AuditLogPersistService} 异步落库，避免在请求链路上同步写 DB 引入尾延迟。</p>
 */
@Slf4j
@Component
public class ApiAuditLogInterceptor implements HandlerInterceptor {

    private static final String ATTR_START = "audit_start_time";

    private final AuditLogPersistService auditLogPersistService;
    private final ClientIpResolver clientIpResolver;

    public ApiAuditLogInterceptor(AuditLogPersistService auditLogPersistService,
                                  ClientIpResolver clientIpResolver) {
        this.auditLogPersistService = auditLogPersistService;
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
        request.setAttribute(ATTR_START, System.currentTimeMillis());
        return true;
    }

    @Override
    public void afterCompletion(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
            @NonNull Object handler, @Nullable Exception ex) {
        String uri = request.getRequestURI();
        if (skip(uri)) {
            return;
        }
        try {
            Long start = (Long) request.getAttribute(ATTR_START);
            long duration = start == null ? 0L : System.currentTimeMillis() - start;
            String requestId = request.getHeader("X-Request-Id");
            if (requestId == null || requestId.isBlank()
                    || requestId.length() > 64
                    || !requestId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")) {
                requestId = UUID.randomUUID().toString().replace("-", "");
            }
            boolean deprecatedHit = Boolean.TRUE.equals(request.getAttribute(DeprecatedApiInterceptor.ATTR_DEPRECATED_HIT));
            String targetPath = stringAttribute(request, DeprecatedApiInterceptor.ATTR_TARGET_PATH);
            String resourceDomain = stringAttribute(request, DeprecatedApiInterceptor.ATTR_RESOURCE_DOMAIN);

            ApiAuditLog logRecord = ApiAuditLog.builder()
                    .tenantId(CurrentUserContext.get() == null ? null : CurrentUserContext.get().getTenantId())
                    .userId(CurrentUserContext.userIdOrNull())
                    .endpoint(uri)
                    .method(request.getMethod())
                    .requestId(requestId)
                    .clientIp(resolveClientIp(request))
                    .statusCode(response.getStatus())
                    .durationMs(duration)
                    .createdAt(DateTimeUtil.nowUtc())
                    .build();
            auditLogPersistService.persistAsync(logRecord);
            if (deprecatedHit) {
                log.info("deprecated_api_hit method={} endpoint={} targetPath={} resourceDomain={} requestId={} statusCode={} durationMs={}",
                        request.getMethod(), uri, targetPath, resourceDomain, requestId, response.getStatus(), duration);
            }
        } catch (Exception e) {
            log.debug("audit log build failed: {}", e.getMessage());
        }
    }

    private boolean skip(String uri) {
        return uri == null
                || uri.startsWith("/actuator")
                || uri.startsWith("/swagger-ui")
                || uri.startsWith("/v3/api-docs")
                || uri.startsWith("/error")
                || uri.startsWith("/favicon");
    }

    private String resolveClientIp(HttpServletRequest request) {
        // 与限流共用可信代理边界，审计记录的客户端 IP 同样防 XFF 伪造
        return clientIpResolver.resolve(request);
    }

    private String stringAttribute(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value == null ? "" : value.toString();
    }
}
